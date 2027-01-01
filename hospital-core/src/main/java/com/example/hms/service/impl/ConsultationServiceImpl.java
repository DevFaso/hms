package com.example.hms.service.impl;

import com.example.hms.service.i18n.NotificationLocalizer;
import com.example.hms.enums.ConsultationStatus;
import com.example.hms.enums.ConsultationUrgency;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.utility.MessageUtil;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Consultation;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.payload.dto.consultation.CompleteConsultationRequestDTO;
import com.example.hms.payload.dto.consultation.ConsultationRequestDTO;
import com.example.hms.payload.dto.consultation.ConsultationResponseDTO;
import com.example.hms.payload.dto.consultation.ConsultationStatsDTO;
import com.example.hms.payload.dto.consultation.ConsultationUpdateDTO;
import com.example.hms.repository.ConsultationRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.security.audit.CrossTenantReadAudit;
import org.springframework.security.access.AccessDeniedException;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.ConsultationService;
import com.example.hms.service.NotificationService;
import com.example.hms.service.PatientSubjectReadGuard;
import com.example.hms.service.PatientSubjectReaderRoles;
import com.example.hms.utility.ElapsedTime;
import com.example.hms.utility.RoleValidator;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.Hibernate;
import org.springframework.data.domain.Pageable;
import org.springframework.orm.jpa.JpaObjectRetrievalFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import com.example.hms.service.recordaccess.RecordAccessPolicy;
import java.util.Set;
import com.example.hms.service.recordaccess.CrossHospitalRows;
import com.example.hms.service.recordaccess.SensitivityClassifier;
import com.example.hms.service.recordaccess.BreakGlassGate;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class ConsultationServiceImpl implements ConsultationService {
    private com.example.hms.service.notification.ConsultationNotices workNotices;

    @org.springframework.beans.factory.annotation.Autowired
    public void setWorkNotices(com.example.hms.service.notification.ConsultationNotices notices) {
        this.workNotices = notices;
    }

    /** Request properties a refusal names (QA D1352 class, round 30). */
    private static final String FIELD_CONSULTANT_ID = "consultantId";

    private static final String CONSULTATION_CONSULTANT_NOT_FOUND_KEY = "consultation.consultant.notFound";


    /** Entity label carried into the {@code safeInit} lazy-load diagnostics. */
    private static final String ENTITY = "Consultation";

    private final ConsultationRepository consultationRepository;
    private final PatientRepository patientRepository;
    private final HospitalRepository hospitalRepository;
    private final PatientHospitalRegistrationRepository patientHospitalRegistrationRepository;
    private final StaffRepository staffRepository;
    private final EncounterRepository encounterRepository;
    private final RoleValidator roleValidator;
    private final CrossTenantReadAudit crossTenantReadAudit;
    private final RecordAccessPolicy recordAccessPolicy;
    private final CrossHospitalReachRecorder reachRecorder;
    private final SensitivityClassifier sensitivityClassifier;
    private final BreakGlassGate breakGlassGate;
    /**
     * The SLA clock. Injected rather than read from {@code LocalDateTime.now()}
     * so the writer ({@code calculateSlaDueBy}) and every reader that compares
     * against {@code slaDueBy} share one time source — a split between them
     * would skew every overdue comparison by the offset. The bean is
     * {@code Clock.systemDefaultZone()} (TimeConfig), so this is behaviourally
     * identical to what was here before, and now fixable in a test.
     */
    private final Clock clock;
    private final NotificationService notificationService;
    private final PatientSubjectReadGuard subjectReadGuard;
    private final com.example.hms.repository.UserRoleHospitalAssignmentRepository assignmentRepository;
    private final com.example.hms.security.tenant.ActingScopeResolver scopeResolver;

    @Override
    public ConsultationResponseDTO createConsultation(ConsultationRequestDTO request, UUID requestingProviderId) {
        // A consultation is requested at the hospital the caller acts at, for
        // a patient registered there. Another hospital answers exactly as a
        // missing one, and a patient registered only elsewhere exactly as a
        // missing patient: the registration is asked BEFORE the patient is
        // loaded, so a real id and a made-up one cannot be told apart (it used
        // to be a 400 "not registered" for a real patient, a 404 for a fake).
        UUID actingHospitalId = roleValidator.requireActiveHospitalId();
        if (actingHospitalId != null && !actingHospitalId.equals(request.getHospitalId())) {
            throw new ResourceNotFoundException("hospital.notFound", request.getHospitalId());
        }
        if (!patientHospitalRegistrationRepository.existsByPatientIdAndHospitalId(
                request.getPatientId(), request.getHospitalId())) {
            throw new ResourceNotFoundException("patient.notFound", request.getPatientId());
        }

        Patient patient = patientRepository.findByIdUnscoped(request.getPatientId())
            .orElseThrow(() -> new ResourceNotFoundException("patient.notFound", request.getPatientId()));

        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(patient);
        Hospital hospital = hospitalRepository.findClinicalById(request.getHospitalId())
            .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", request.getHospitalId()));

        Staff requestingProvider = resolveRequestingProvider(requestingProviderId, hospital.getId());

        Encounter encounter = null;
        if (request.getEncounterId() != null) {
            encounter = encounterRepository.findById(request.getEncounterId())
                .filter(e -> belongsTo(e, patient, hospital))
                .orElseThrow(() -> new ResourceNotFoundException("encounter.notfound", request.getEncounterId()));
        }

        Staff consultant = null;
        if (request.getPreferredConsultantId() != null) {
            // QA D715: resolved AT this hospital only (the old lookup fell back to
            // the person's first staff row anywhere, so a doctor of another
            // hospital was accepted and the consult could never be answered), and
            // refused rather than silently dropped when it is not a doctor here.
            consultant = resolveStaffAt(request.getPreferredConsultantId(), hospital.getId())
                .orElseThrow(() -> new BusinessException("consultation.consultant.notAtHospital"));
            requireConsultantAtHospital(consultant, hospital.getId());
            // QA D955 class: a consult asks a colleague, from its creation on.
            if (com.example.hms.security.CallerIdentity.sameUser(requestingProvider, consultant)) {
                throw new BusinessException("consultation.consultant.notRequester");
            }
        }

        LocalDateTime slaDueBy = calculateSlaDueBy(request.getUrgency());

        Consultation consultation = Consultation.builder()
            .patient(patient)
            .hospital(hospital)
            .requestingProvider(requestingProvider)
            .consultant(consultant)
            .encounter(encounter)
            .consultationType(request.getConsultationType())
            .specialtyRequested(request.getSpecialtyRequested())
            .reasonForConsult(request.getReasonForConsult())
            .clinicalQuestion(request.getClinicalQuestion())
            .relevantHistory(request.getRelevantHistory())
            .currentMedications(request.getCurrentMedications())
            .urgency(request.getUrgency())
            .status(ConsultationStatus.REQUESTED)
            .requestedAt(LocalDateTime.now(clock))
            .slaDueBy(slaDueBy)
            .isCurbside(request.getIsCurbside() != null ? request.getIsCurbside() : Boolean.FALSE)
            .build();

        Consultation saved = consultationRepository.save(consultation);
        if (workNotices != null) {
            workNotices.requested(saved.getUrgency(), consultant, hospital.getId(), saved.getId(),
                requestingProvider.getUser() == null ? null : requestingProvider.getUser().getUsername());
        }
        log.info("Created consultation ID {} for patient {} requesting {} specialty", 
            saved.getId(), patient.getId(), request.getSpecialtyRequested());

        return toResponseDTO(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public ConsultationResponseDTO getConsultation(UUID consultationId) {
        return toResponseDTO(getConsultationInScope(consultationId));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ConsultationResponseDTO> getConsultationsForPatient(UUID patientId) {
        // A patient caller reads only their own. Another patient's id answers
        // exactly as an id that matches no row does -- an empty list -- and
        // before the hospital lookup below, which can answer differently.
        if (!subjectReadGuard.mayRead(PatientSubjectReaderRoles.CONSULTATIONS_BY_PATIENT, patientId)) {
            return List.of();
        }
        if (subjectReadGuard.ownsAsItsPatient(patientId)) {
            // Their own record, read as its patient wherever it was written: a
            // patient, or staff who are also this patient (#754's rule) — which
            // is what /me/patient/consultations serves a nurse who was a
            // patient at another hospital; the staff branch below held her to
            // the hospital she works at. Not a disclosure: no reach recorded.
            return consultationRepository.findByPatient_IdOrderByRequestedAtDesc(patientId).stream()
                .map(this::toResponseDTO)
                .map(ConsultationServiceImpl::asReadByPatient)
                .toList();
        }
        // ── Tenant isolation ──
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId == null) {
            return consultationRepository.findByPatient_IdOrderByRequestedAtDesc(patientId).stream()
                .map(this::toResponseDTO)
                .toList();
        }
        // E9 #59b — consultations follow the patient across the readable
        // hospitals, at the database rather than by loading every tenant's
        // rows and keeping the acting hospital's. A foreign consultation in a
        // sensitive category (decision D3) is withheld here and opens through
        // break-the-glass (E9 #62); every foreign row surfaced is accounted.
        UUID requesterUserId = roleValidator.getCurrentUserId();
        Set<UUID> readable = recordAccessPolicy.readableHospitalIds(requesterUserId, patientId, activeHospitalId);
        boolean unlocked = breakGlassGate.isUnlocked(requesterUserId, patientId, activeHospitalId);
        List<Consultation> consultations = consultationRepository
            .findByPatient_IdAndHospital_IdInOrderByRequestedAtDesc(patientId, readable).stream()
            .filter(c -> CrossHospitalRows.maySurface(c.getHospital(), activeHospitalId, sensitivityClassifier.effectiveCategory(c), unlocked))
            .toList();
        reachRecorder.recordReach(patientId, activeHospitalId, requesterUserId, null,
            CrossHospitalReachRecorder.reachOf(consultations.stream().map(c -> CrossHospitalReachRecorder.hospitalIdOf(c.getHospital())).toList(), activeHospitalId),
            "Cross-hospital consultation read on the treatment relationship");
        return consultations.stream()
            .map(this::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ConsultationResponseDTO> getConsultationsForPortalPatient(UUID patientId) {
        return consultationRepository.findByPatient_IdOrderByRequestedAtDesc(patientId).stream()
            .map(this::toResponseDTO)
            .map(ConsultationServiceImpl::asReadByPatient)
            .toList();
    }

    /**
     * QA D1910 class (round 53): the consultant's note, recommendations and
     * follow-up are written while the consultation is still open (the update,
     * the assignment and the scheduling notes are clinician-to-clinician
     * working text). The patient reads them once the consultant has completed
     * the consultation, never before: an unfinished opinion is not the
     * patient's yet.
     */
    static ConsultationResponseDTO asReadByPatient(ConsultationResponseDTO dto) {
        if (dto != null && dto.getStatus() != ConsultationStatus.COMPLETED) {
            dto.setConsultantNote(null);
            dto.setRecommendations(null);
            dto.setFollowUpInstructions(null);
        }
        // QA D1960: why it was declined or cancelled stays between the clinicians.
        return com.example.hms.service.support.PatientSafeView.consultation(dto);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ConsultationResponseDTO> getConsultationsForHospital(UUID hospitalId, ConsultationStatus status) {
        // ── Tenant isolation ──
        // The hospital arrives as a PATH variable, which made it a trusted
        // claim: a doctor or hospital-admin at hospital A could read hospital
        // B's consultations — patient name, MRN, reason for consult — just by
        // typing B's UUID into the URL. Unlike the optional @RequestParam reads
        // above, a path hospital is the caller's stated intent, so it is
        // validated rather than silently replaced: asking for a tenant you are
        // not in is refused, not quietly answered with your own data.
        return listForHospital(requireReadableHospital(hospitalId), status);
    }

    /**
     * The list itself, for a scope that is ALREADY resolved. Split out so
     * getAllConsultations — which has just resolved the scope for itself — does
     * not resolve it a second time by re-entering the public method.
     */
    private List<ConsultationResponseDTO> listForHospital(UUID hospitalId, ConsultationStatus status) {
        List<Consultation> consultations;
        if (status != null) {
            consultations = consultationRepository.findByHospital_IdAndStatusOrderByRequestedAtDesc(hospitalId, status);
        } else {
            // No status filter ⇒ return ALL consultations for the hospital, matching
            // the semantics of the cross-tenant SUPER_ADMIN path (which also
            // returns all statuses) and matching the dashboard "Total Consultations"
            // tile (which reads count(*) with no filter). Previously this fell
            // through to findByHospitalAndStatuses with the 4 "active" statuses
            // hard-coded — that silently hid COMPLETED / CANCELLED / DECLINED rows
            // and produced the "Dashboard says 3, list shows 0" UX bug. Pending /
            // active-only worklists already have their own dedicated endpoints
            // (`/consultations/hospital/{id}/pending`).
            consultations = consultationRepository.findByHospital_IdOrderByRequestedAtDesc(hospitalId);
        }
        return consultations.stream()
            .map(this::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ConsultationResponseDTO> getAllConsultations(ConsultationStatus status) {
        // ── Tenant isolation ──
        // Super-admin in global view (no chip / no X-Hospital-Id header)
        // gets the unscoped path so the list matches the dashboard tile,
        // which uses consultationRepository.count() (no scope filter).
        // Without this carve-out, a super-admin whose JWT carries a
        // primary-hospital fallback would see a scoped list (often 0)
        // while the dashboard count shows the system-wide total —
        // exactly the symptom the develop-deployment review surfaced
        // (count tile 3, list page "No consultations across any of your
        // hospitals"). Mirrors the SuperAdminDashboardServiceImpl
        // getRecentPrescriptions fix and the
        // ConsultationServiceImpl#getRecentForSuperAdmin pattern.
        //
        // A correction to what this comment used to say. It claimed the
        // carve-out keys on the JWT claim ALONE and deliberately not on
        // authorities, so that an inflated authority list could not reach a
        // cross-tenant read. That is not what the code does: JwtTokenProvider
        // builds the flag as `claim || authorities.anyMatch(ROLE_SUPER_ADMIN)`,
        // so ctx.isSuperAdmin() is authority-derived too, and the OIDC resolver
        // has no claim to read at all. The stated guarantee never held, and a
        // reader relying on it would mis-model the blast radius. Making the
        // signal genuinely claim-only is a security change of its own — it
        // would revoke global view from real super-admins on the OIDC path —
        // so it is recorded as standing debt rather than slipped in here.
        UUID activeHospitalId = resolveReadScope(null);
        if (activeHospitalId != null) {
            // The shared body, not the public method: the scope is already
            // resolved here, and re-entering the public entry point would
            // resolve it again. A private call also needs no proxy hop — this
            // method is itself @Transactional(readOnly = true), so the inner
            // work already runs in that transaction.
            return listForHospital(activeHospitalId, status);
        }
        List<Consultation> consultations;
        if (status != null) {
            consultations = consultationRepository.findByStatusOrderByRequestedAtDesc(status);
        } else {
            consultations = consultationRepository.findAllByOrderByRequestedAtDesc();
        }
        return consultations.stream()
            .map(this::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ConsultationResponseDTO> getRecentForSuperAdmin(Pageable pageable) {
        UUID hospitalId = com.example.hms.security.tenant.ActingScopeResolver
            .superAdminPinnedHospitalIdOrNull();
        return (hospitalId == null ? consultationRepository.findAll(pageable)
            : consultationRepository.findByHospital_Id(hospitalId, pageable))
            .map(this::toResponseDTO)
            .getContent();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ConsultationResponseDTO> getConsultationsRequestedBy(UUID providerId) {
        // ── Tenant isolation ──
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        List<Consultation> consultations = consultationRepository.findByRequestingProvider_IdOrderByRequestedAtDesc(providerId,
            com.example.hms.service.support.StaffRecords.hospitalOr(staffRepository, activeHospitalId, providerId));
        if (activeHospitalId != null) {
            consultations = consultations.stream()
                .filter(c -> c.getHospital() != null && activeHospitalId.equals(c.getHospital().getId()))
                .toList();
        }
        return consultations.stream()
            .map(this::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ConsultationResponseDTO> getConsultationsAssignedTo(UUID consultantId, ConsultationStatus status) {
        // ── Tenant isolation ──
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        UUID at = com.example.hms.service.support.StaffRecords.hospitalOr(staffRepository, activeHospitalId, consultantId);
        List<Consultation> consultations;
        if (status != null) {
            consultations = consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(consultantId, at, status);
        } else {
            consultations = consultationRepository.findByConsultant_IdOrderByRequestedAtDesc(consultantId, at);
        }
        if (activeHospitalId != null) {
            consultations = consultations.stream()
                .filter(c -> c.getHospital() != null && activeHospitalId.equals(c.getHospital().getId()))
                .toList();
        }
        return consultations.stream()
            .map(this::toResponseDTO)
            .toList();
    }

    @Override
    public ConsultationResponseDTO acknowledgeConsultation(UUID consultationId, UUID consultantId) {
        Consultation consultation = lockConsultationInScope(consultationId);

        if (consultation.getStatus() != ConsultationStatus.ASSIGNED &&
            consultation.getStatus() != ConsultationStatus.REQUESTED) {
            throw new BusinessException("consultation.acknowledge.badStatus", consultation.getStatus());
        }

        // The caller here is the AUTHENTICATED principal, so what arrives is a
        // users.id — while Staff has its own primary key and a separate user_id
        // FK. findById(users.id) therefore never matched and this endpoint threw
        // "Consultant not found" for every real caller: the Acknowledge button
        // in the portal has been dead. resolveStaff already handles both id
        // shapes and is what the create path uses.
        // Resolved at the consultation's hospital only, and the caller must be a
        // doctor there (QA D715). A consult already addressed to someone else is
        // theirs to acknowledge; taking it over is a reassignment (QA D704).
        Staff consultant = resolveStaffAt(consultantId, consultation.getHospital() != null
                ? consultation.getHospital().getId() : null)
            .orElseThrow(() -> new ResourceNotFoundException(CONSULTATION_CONSULTANT_NOT_FOUND_KEY, consultantId));
        requireConsultantAtHospital(consultant, consultation);
        requireAcknowledger(consultation);

        consultation.setConsultant(consultant);
        consultation.setStatus(ConsultationStatus.ACKNOWLEDGED);
        consultation.setAcknowledgedAt(LocalDateTime.now(clock));

        Consultation saved = consultationRepository.save(consultation);
        log.info("Consultation {} acknowledged by consultant {}", consultationId, consultantId);

        return toResponseDTO(saved);
    }

    @Override
    public ConsultationResponseDTO updateConsultation(UUID consultationId, ConsultationUpdateDTO updateDTO) {
        Consultation consultation = lockConsultationInScope(consultationId);

        // QA D735: changing the consultant here is a reassignment (coordinator
        // only); the schedule is the consultant's or the coordinator's; the
        // clinical answer is the assigned consultant's alone.
        boolean changesConsultant = updateDTO.getConsultantId() != null && !updateDTO.getConsultantId().equals(consultation.getConsultant() != null ? consultation.getConsultant().getId() : null);
        boolean changesClinical = updateDTO.getConsultantNote() != null || updateDTO.getRecommendations() != null
            || updateDTO.getFollowUpRequired() != null || updateDTO.getFollowUpInstructions() != null;
        requireUpdater(consultation, changesConsultant, changesClinical, updateDTO.getScheduledAt() != null);
        if (consultation.getStatus() == ConsultationStatus.COMPLETED
                || consultation.getStatus() == ConsultationStatus.CANCELLED
                || consultation.getStatus() == ConsultationStatus.DECLINED) {
            throw new BusinessException("consultation.schedule.badStatus", consultation.getStatus());
        }

        if (changesConsultant) {
            Staff consultant = resolveStaffAt(updateDTO.getConsultantId(), consultation.getHospital() != null ? consultation.getHospital().getId() : null)
                .orElseThrow(() -> new ResourceNotFoundException(CONSULTATION_CONSULTANT_NOT_FOUND_KEY, updateDTO.getConsultantId()));
            requireConsultantAtHospital(consultant, consultation);
            consultation.setConsultant(consultant);
        }

        if (updateDTO.getScheduledAt() != null) {
            consultation.setScheduledAt(updateDTO.getScheduledAt());
            if (consultation.getStatus() == ConsultationStatus.ACKNOWLEDGED ||
                consultation.getStatus() == ConsultationStatus.ASSIGNED ||
                consultation.getStatus() == ConsultationStatus.REQUESTED) {
                consultation.setStatus(ConsultationStatus.SCHEDULED);
            }
        }

        applyClinicalAnswer(consultation, updateDTO);

        Consultation saved = consultationRepository.save(consultation);
        return toResponseDTO(saved);
    }

    private static void applyClinicalAnswer(Consultation consultation, ConsultationUpdateDTO updateDTO) {
        if (updateDTO.getConsultantNote() != null) {
            consultation.setConsultantNote(updateDTO.getConsultantNote());
        }
        if (updateDTO.getRecommendations() != null) {
            consultation.setRecommendations(updateDTO.getRecommendations());
        }
        if (updateDTO.getFollowUpRequired() != null) {
            consultation.setFollowUpRequired(updateDTO.getFollowUpRequired());
        }
        if (updateDTO.getFollowUpInstructions() != null) {
            consultation.setFollowUpInstructions(updateDTO.getFollowUpInstructions());
        }
    }

    @Override
    public ConsultationResponseDTO completeConsultation(UUID consultationId, CompleteConsultationRequestDTO request) {
        Consultation consultation = lockConsultationInScope(consultationId);

        if (consultation.getStatus() == ConsultationStatus.COMPLETED) {
            throw new BusinessException("consultation.complete.alreadyCompleted");
        }
        if (consultation.getStatus() == ConsultationStatus.CANCELLED) {
            throw new BusinessException("consultation.complete.cancelled");
        }
        // QA D704: only the assigned consultant, and only once they took it on.
        requireAssignedConsultant(consultation);
        if (consultation.getStatus() != ConsultationStatus.ACKNOWLEDGED
                && consultation.getStatus() != ConsultationStatus.IN_PROGRESS) {
            throw new BusinessException("consultation.complete.badStatus", consultation.getStatus());
        }

        consultation.setRecommendations(request.getRecommendations());
        if (request.getConsultantNote() != null) {
            consultation.setConsultantNote(request.getConsultantNote());
        }
        if (request.getFollowUpRequired() != null) {
            consultation.setFollowUpRequired(request.getFollowUpRequired());
        }
        if (request.getFollowUpInstructions() != null) {
            consultation.setFollowUpInstructions(request.getFollowUpInstructions());
        }

        consultation.setStatus(ConsultationStatus.COMPLETED);
        consultation.setCompletedAt(LocalDateTime.now(clock));

        Consultation saved = consultationRepository.save(consultation);
        log.info("Consultation {} completed", consultationId);

        // Notify the requesting provider
        try {
            if (consultation.getRequestingProvider() != null) {
                String requesterUsername = consultation.getRequestingProvider().getUser().getUsername();
                // Read by the requesting provider, in their language (QA D665).
                Object consultantName = consultation.getConsultant() != null
                    ? consultation.getConsultant().getFullName()
                    : NotificationLocalizer.key("consultation.completed.consultantFallback");
                Object patientName = consultation.getPatient() != null
                    ? consultation.getPatient().getFullName()
                    : NotificationLocalizer.key("patient.fallback.yours");
                notificationService.createNotification("consultation.completed.notification",
                    new Object[]{patientName, consultation.getSpecialtyRequested(), consultantName},
                    requesterUsername, "CONSULTATION_UPDATE");
            }
        } catch (Exception e) {
            log.warn("Failed to send completion notification for consultation {}: {}", consultationId, e.getMessage());
        }

        return toResponseDTO(saved);
    }

    @Override
    public ConsultationResponseDTO cancelConsultation(UUID consultationId, String cancellationReason) {
        Consultation consultation = lockConsultationInScope(consultationId);

        if (consultation.getStatus() == ConsultationStatus.COMPLETED) {
            throw new BusinessException("consultation.cancel.completed");
        }

        if (consultation.getStatus() == ConsultationStatus.CANCELLED) {
            throw new BusinessException("consultation.cancel.alreadyCancelled");
        }
        requireRequesterOrSuperAdmin(consultation);
        // QA D1098: the request DTO's @NotBlank holds at the edge; any other caller states why too.
        String reason = com.example.hms.service.support.CancelledOrders.requireCancelReason(cancellationReason, "cancellationReason");

        consultation.setStatus(ConsultationStatus.CANCELLED);
        consultation.setCancelledAt(LocalDateTime.now(clock));
        consultation.setCancellationReason(reason);

        Consultation saved = consultationRepository.save(consultation);
        log.info("Consultation {} cancelled: {}", consultationId, cancellationReason);

        return toResponseDTO(saved);
    }

    @Override
    public ConsultationResponseDTO scheduleConsultation(UUID consultationId, LocalDateTime scheduledAt, String scheduleNote) {
        Consultation consultation = lockConsultationInScope(consultationId);

        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(consultation.getPatient());
        if (consultation.getStatus() == ConsultationStatus.COMPLETED ||
            consultation.getStatus() == ConsultationStatus.CANCELLED ||
            consultation.getStatus() == ConsultationStatus.DECLINED) {
            throw new BusinessException("consultation.schedule.badStatus", consultation.getStatus());
        }
        requireAssignedConsultantOrCoordinator(consultation);

        consultation.setScheduledAt(scheduledAt);
        consultation.setStatus(ConsultationStatus.SCHEDULED);
        if (scheduleNote != null && !scheduleNote.isBlank()) {
            consultation.setConsultantNote(scheduleNote);
        }

        Consultation saved = consultationRepository.save(consultation);
        log.info("Consultation {} scheduled for {}", consultationId, scheduledAt);

        return toResponseDTO(saved);
    }

    @Override
    public ConsultationResponseDTO startConsultation(UUID consultationId) {
        Consultation consultation = lockConsultationInScope(consultationId);

        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(consultation.getPatient());
        if (consultation.getStatus() != ConsultationStatus.SCHEDULED &&
            consultation.getStatus() != ConsultationStatus.ACKNOWLEDGED &&
            consultation.getStatus() != ConsultationStatus.ASSIGNED) {
            throw new BusinessException("consultation.start.badStatus", consultation.getStatus());
        }
        requireAssignedConsultant(consultation);

        consultation.setStatus(ConsultationStatus.IN_PROGRESS);
        consultation.setStartedAt(LocalDateTime.now(clock));

        Consultation saved = consultationRepository.save(consultation);
        log.info("Consultation {} started", consultationId);

        return toResponseDTO(saved);
    }

    @Override
    public ConsultationResponseDTO declineConsultation(UUID consultationId, String declineReason) {
        Consultation consultation = lockConsultationInScope(consultationId);

        if (consultation.getStatus() == ConsultationStatus.COMPLETED) {
            throw new BusinessException("consultation.decline.completed");
        }
        if (consultation.getStatus() == ConsultationStatus.CANCELLED) {
            throw new BusinessException("consultation.decline.cancelled");
        }
        if (consultation.getStatus() == ConsultationStatus.DECLINED) {
            throw new BusinessException("consultation.decline.alreadyDeclined");
        }
        requireAssignedConsultant(consultation);

        consultation.setStatus(ConsultationStatus.DECLINED);
        consultation.setDeclinedAt(LocalDateTime.now(clock));
        consultation.setDeclineReason(declineReason);

        Consultation saved = consultationRepository.save(consultation);
        log.info("Consultation {} declined: {}", consultationId, declineReason);

        return toResponseDTO(saved);
    }

    @Override
    public ConsultationResponseDTO assignConsultation(UUID consultationId, UUID consultantId, UUID assignedById, String assignmentNote) {
        Consultation consultation = lockConsultationInScope(consultationId);

        if (consultation.getStatus() != ConsultationStatus.REQUESTED) {
            throw new BusinessException("consultation.assign.badStatus", consultation.getStatus());
        }
        // QA D704/D735: assigning is the coordinator's call, never a self-claim
        // of someone else's consult by any doctor.
        requireCoordinator(consultation);

        Staff consultant = resolveStaffAt(consultantId, consultation.getHospital() != null ? consultation.getHospital().getId() : null)
            .orElseThrow(() -> new ResourceNotFoundException(CONSULTATION_CONSULTANT_NOT_FOUND_KEY, consultantId));
        requireConsultantAtHospital(consultant, consultation);

        consultation.setConsultant(consultant);
        consultation.setStatus(ConsultationStatus.ASSIGNED);
        consultation.setAssignedAt(LocalDateTime.now(clock));
        consultation.setAssignedById(assignedById);
        if (assignmentNote != null && !assignmentNote.isBlank()) {
            consultation.setConsultantNote(assignmentNote);
        }

        Consultation saved = consultationRepository.save(consultation);
        log.info("Consultation {} assigned to consultant {} by {}", consultationId, consultantId, assignedById);

        // Notify the assigned consultant
        try {
            String consultantUsername = consultant.getUser().getUsername();
            // Read by the consultant, in their language (QA D665).
            Object patientName = consultation.getPatient() != null
                ? consultation.getPatient().getFullName()
                : NotificationLocalizer.key("patient.fallback.indefinite");
            notificationService.createNotification("consultation.assigned.notification",
                new Object[]{patientName, consultation.getSpecialtyRequested(), consultation.getUrgency()},
                consultantUsername, "CONSULTATION_UPDATE");
        } catch (Exception e) {
            log.warn("Failed to send assignment notification for consultation {}: {}", consultationId, e.getMessage());
        }

        return toResponseDTO(saved);
    }

    @Override
    public ConsultationResponseDTO reassignConsultation(UUID consultationId, UUID consultantId, UUID assignedById, String reassignmentReason) {
        Consultation consultation = lockConsultationInScope(consultationId);

        if (consultation.getStatus() == ConsultationStatus.COMPLETED) {
            throw new BusinessException("consultation.reassign.completed");
        }
        if (consultation.getStatus() == ConsultationStatus.CANCELLED) {
            throw new BusinessException("consultation.reassign.cancelled");
        }
        Staff consultant = resolveStaffAt(consultantId, consultation.getHospital() != null ? consultation.getHospital().getId() : null)
            .orElseThrow(() -> new ResourceNotFoundException(CONSULTATION_CONSULTANT_NOT_FOUND_KEY, consultantId));
        requireReassigner(consultation, consultant, reassignmentReason);
        requireConsultantAtHospital(consultant, consultation);

        UUID previousConsultantId = consultation.getConsultant() != null ? consultation.getConsultant().getId() : null;
        consultation.setConsultant(consultant);
        consultation.setStatus(ConsultationStatus.ASSIGNED);
        consultation.setAssignedAt(LocalDateTime.now(clock));
        consultation.setAssignedById(assignedById);

        Consultation saved = consultationRepository.save(consultation);
        log.info("Consultation {} reassigned from {} to {} — reason: {}", consultationId, previousConsultantId, consultantId, reassignmentReason);
        return toResponseDTO(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ConsultationResponseDTO> getPendingConsultations(UUID hospitalId) {
        // Path-supplied hospital — validated, not trusted. See
        // getConsultationsForHospital above.
        hospitalId = requireReadableHospital(hospitalId);

        List<Consultation> consultations = consultationRepository.findByHospitalAndStatuses(
            hospitalId,
            Arrays.asList(ConsultationStatus.REQUESTED, ConsultationStatus.ACKNOWLEDGED)
        );
        return consultations.stream()
            .map(this::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ConsultationResponseDTO> getMyConsultations(UUID callerId) {
        // Same users.id-vs-Staff.id mismatch as acknowledgeConsultation, but it
        // failed silently: findByConsultant_Id matches a Staff id, the caller
        // supplies a users.id, so the tab rendered an empty list for everyone
        // and looked like "you have no consultations" rather than a bug.
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        UUID consultantStaffId = resolveStaff(callerId, activeHospitalId)
            .map(Staff::getId)
            .orElse(callerId);
        List<Consultation> consultations = consultationRepository.findByConsultant_IdOrderByRequestedAtDesc(consultantStaffId,
            com.example.hms.service.support.StaffRecords.hospitalOr(staffRepository, activeHospitalId, consultantStaffId));
        if (activeHospitalId != null) {
            consultations = consultations.stream()
                .filter(c -> c.getHospital() != null && activeHospitalId.equals(c.getHospital().getId()))
                .toList();
        }
        return consultations.stream().map(this::toResponseDTO).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ConsultationResponseDTO> getOverdueConsultations(UUID hospitalId) {
        // ── Tenant isolation ──
        // The caller's hospitalId arrives as an optional @RequestParam, so it
        // is a claim, not a scope: resolveReadScope decides server-side and the
        // predicate now lives in the query rather than in a stream filter here.
        UUID scope = resolveReadScope(hospitalId);

        List<ConsultationStatus> terminalStatuses = Arrays.asList(
            ConsultationStatus.COMPLETED, ConsultationStatus.CANCELLED, ConsultationStatus.DECLINED);
        List<Consultation> overdue =
            consultationRepository.findOverdueConsultations(LocalDateTime.now(clock), terminalStatuses, scope);

        auditIfCrossTenant(scope, "overdue-consultations", overdue.size());
        return overdue.stream().map(this::toResponseDTO).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ConsultationStatsDTO getStats(UUID hospitalId) {
        // ── Tenant isolation ──
        // Same rule as getOverdueConsultations, and for the same reason: this
        // took the caller's hospitalId at face value, so omitting the optional
        // param aggregated every tenant in the deployment — totals, per-status
        // counts, SLA averages and the specialty breakdown. Its guard is the
        // WIDEST of the consultation reads (NURSE and MIDWIFE on top of the
        // rest), so it was the cheapest of them to reach.
        UUID scope = resolveReadScope(hospitalId);
        List<Consultation> all = consultationRepository.findAllByOrderByRequestedAtDesc();
        if (scope != null) {
            all = all.stream()
                .filter(c -> c.getHospital() != null && scope.equals(c.getHospital().getId()))
                .toList();
        }
        auditIfCrossTenant(scope, "consultation-stats", all.size());

        List<ConsultationStatus> terminalStatuses = Arrays.asList(
            ConsultationStatus.COMPLETED, ConsultationStatus.CANCELLED, ConsultationStatus.DECLINED);
        LocalDateTime now = LocalDateTime.now(clock);

        long total = all.size();
        long requested = all.stream().filter(c -> c.getStatus() == ConsultationStatus.REQUESTED).count();
        long active = all.stream().filter(c -> List.of(ConsultationStatus.ASSIGNED,
            ConsultationStatus.ACKNOWLEDGED, ConsultationStatus.SCHEDULED,
            ConsultationStatus.IN_PROGRESS).contains(c.getStatus())).count();
        long completed = all.stream().filter(c -> c.getStatus() == ConsultationStatus.COMPLETED).count();
        long cancelled = all.stream().filter(c -> c.getStatus() == ConsultationStatus.CANCELLED).count();
        long declined = all.stream().filter(c -> c.getStatus() == ConsultationStatus.DECLINED).count();
        long overdue = all.stream().filter(c ->
            c.getSlaDueBy() != null && c.getSlaDueBy().isBefore(now)
            && !terminalStatuses.contains(c.getStatus())).count();

        double avgHoursToAssign = all.stream()
            .filter(c -> c.getAssignedAt() != null && c.getRequestedAt() != null)
            .mapToLong(c -> ElapsedTime.minutesBetween(c.getRequestedAt(), c.getAssignedAt()))
            .average().orElse(0) / 60.0;

        double avgHoursToComplete = all.stream()
            .filter(c -> c.getCompletedAt() != null && c.getRequestedAt() != null)
            .mapToLong(c -> ElapsedTime.minutesBetween(c.getRequestedAt(), c.getCompletedAt()))
            .average().orElse(0) / 60.0;

        Map<String, Long> bySpecialty = all.stream()
            .filter(c -> c.getSpecialtyRequested() != null)
            .collect(Collectors.groupingBy(Consultation::getSpecialtyRequested, Collectors.counting()))
            .entrySet().stream()
            .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
            .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue,
                (a, b) -> a, LinkedHashMap::new));

        return ConsultationStatsDTO.builder()
            .total(total).requested(requested).active(active)
            .completed(completed).cancelled(cancelled).declined(declined).overdue(overdue)
            .avgHoursToAssign(Math.round(avgHoursToAssign * 10.0) / 10.0)
            .avgHoursToComplete(Math.round(avgHoursToComplete * 10.0) / 10.0)
            .bySpecialty(bySpecialty)
            .build();
    }

    // Helper methods

    private Consultation getConsultationEntity(UUID consultationId) {
        return consultationRepository.findById(consultationId)
            .orElseThrow(() -> new ResourceNotFoundException("consultation.notFound", consultationId));
    }

    /**
     * ── Tenant isolation ── the consultation, only when it belongs to the
     * hospital the caller acts at; a foreign one answers exactly as a missing
     * id. {@code requireActiveHospitalId} is null only for a super-admin in
     * global view, who keeps unrestricted access.
     *
     * <p>The rule for every consultation write as well as the read: a
     * consultation is acted on at its own hospital. A consultant working at
     * another hospital is NOT meant to act on it from there — the portal
     * assigns consultants from the consultation's own hospital's staff list
     * ({@code consultations.ts} {@code loadAssignableStaff(c.hospitalId)}),
     * and the consultant's own worklists ({@link #getConsultationsAssignedTo},
     * {@link #getMyConsultations}) show only the active hospital's rows, so a
     * cross-hospital action was never a flow, only an unchecked path.
     */
    private Consultation lockConsultationInScope(UUID consultationId) {
        // QA r127 A-02 class: a transition checks the status of a row no other request can change meanwhile. The
        // lock query is the request's first read of the row; the scoped read then answers with that locked copy.
        consultationRepository.findByIdForUpdate(consultationId);
        return getConsultationInScope(consultationId);
    }

    private Consultation getConsultationInScope(UUID consultationId) {
        Consultation consultation = getConsultationEntity(consultationId);
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId != null && consultation.getHospital() != null
                && !activeHospitalId.equals(consultation.getHospital().getId())) {
            throw new ResourceNotFoundException("consultation.notFound", consultationId);
        }
        return consultation;
    }

    /**
     * The consultant a consultation is given to must hold an active assignment
     * at the consultation's hospital: the consultation is acted on there (see
     * {@link #getConsultationInScope}), so a consultant from elsewhere could
     * never see it in their worklist or act on it. Input validation, answered
     * 400 with a translated message — the consultant id was the caller's own
     * pick from that hospital's staff list, so nothing is disclosed.
     */
    private void requireConsultantAtHospital(Staff consultant, Consultation consultation) {
        requireConsultantAtHospital(consultant, consultation.getHospital() != null ? consultation.getHospital().getId() : null);
        // QA D955 class: a consult asks a colleague; the requester is never its consultant.
        if (com.example.hms.security.CallerIdentity.sameUser(consultation.getRequestingProvider(), consultant)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_CONSULTANT_ID, "consultation.consultant.notRequester");
        }
    }

    private void requireConsultantAtHospital(Staff consultant, UUID hospitalId) {
        // QA r112 R112-01: a consult is work for the consultant; someone who has left is never named
        // (an active assignment alone passed while the staff record or the account was deactivated).
        com.example.hms.service.support.ActivePractitionerGuard.require(consultant, FIELD_CONSULTANT_ID);
        UUID userId = consultant.getUser() != null ? consultant.getUser().getId() : null;
        // Review of #1739: the staff record chosen is itself one of this hospital's, not only its account: a
        // person with staff records at two hospitals was named through the other hospital's record.
        boolean recordHere = consultant.getHospital() != null && hospitalId != null
            && hospitalId.equals(consultant.getHospital().getId());
        if (!recordHere || userId == null
                || assignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(userId, hospitalId).isEmpty()) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_CONSULTANT_ID, "consultation.consultant.notAtHospital");
        }
        // Review of #1739: and again under the staff row's lock, read fresh (deactivation takes the same lock).
        com.example.hms.service.support.ActivePractitionerGuard.requireUnderLock(staffRepository, consultant, hospitalId, FIELD_CONSULTANT_ID);
        // QA D715: an assignment of ANY role used to pass, so a consult could be
        // addressed to a nurse, who never sees it in a consultant worklist. The
        // consultant answers a medical question: a doctor at that hospital.
        if (!isPhysicianAt(userId, hospitalId)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_CONSULTANT_ID, "consultation.consultant.notPhysician");
        }
    }

    private boolean isPhysicianAt(UUID userId, UUID hospitalId) {
        return roleValidator.isDoctor(userId, hospitalId)
            || roleValidator.isPhysician(userId, hospitalId)
            || roleValidator.isSurgeon(userId, hospitalId);
    }

    /**
     * QA D704: the consultant's own steps (acknowledge a consult addressed to
     * someone, start, complete, decline) belong to the consultant the
     * consultation is addressed to. Any doctor used to be able to complete
     * someone else's consult straight from REQUESTED, which then locked the
     * real consultant out. Handing it to someone else is the assign/reassign
     * endpoints' job. The consultation was already resolved in the caller's
     * scope, and the message names only what the caller would have to be.
     */
    private void requireAssignedConsultant(Consultation consultation) {
        UUID caller = roleValidator.getCurrentUserId();
        Staff consultant = consultation.getConsultant();
        UUID consultantUserId = consultant != null && consultant.getUser() != null ? consultant.getUser().getId() : null;
        if (caller == null || !caller.equals(consultantUserId)) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw("consultation.notAssignedConsultant"));
        }
    }

    /**
     * QA D704/D735/D749: who may decide who answers a consult — the requester
     * (whatever clinical role created it) or a verified super-admin. Any other doctor could assign it to himself and
     * then acknowledge, start and complete it.
     */
    private void requireCoordinator(Consultation consultation) {
        if (!isCoordinator(consultation)) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw("consultation.assign.notCoordinator"));
        }
    }

    /** The role the consultation write endpoints ask for in their {@code @PreAuthorize}: held on the caller's own. */
    private static boolean ownsRole(String... roles) {
        var authentication = org.springframework.security.core.context.SecurityContextHolder.getContext()
            .getAuthentication();
        return authentication != null
            && com.example.hms.security.ClinicalActor.holdsOwnRoleQuietly(authentication, roles);
    }

    private boolean isCoordinator(Consultation consultation) {
        if (scopeResolver.isVerifiedSuperAdmin()) {
            return true;
        }
        UUID caller = roleValidator.getCurrentUserId();
        if (caller == null) {
            return false;
        }
        Staff requester = consultation.getRequestingProvider();
        // QA D749: a hospital admin is deliberately not a coordinator (decision
        // D5: HOSPITAL_ADMIN stays off the chart, the endpoints never admit the
        // role), so the refusal message no longer promises one can assign.
        return requester != null && requester.getUser() != null && caller.equals(requester.getUser().getId());
    }

    /**
     * QA D735: acknowledging a consult already addressed to a doctor is that
     * doctor's step; acknowledging an unaddressed one makes the caller its
     * consultant, which is an assignment and therefore the coordinator's call.
     * Otherwise any doctor could take over a REQUESTED consult via /acknowledge.
     */
    private void requireAcknowledger(Consultation consultation) {
        if (consultation.getConsultant() != null) {
            requireAssignedConsultant(consultation);
        } else {
            requireCoordinator(consultation);
        }
    }

    /**
     * QA D735/D749: who may reassign — a coordinator (the requester or a
     * verified super-admin), or the CURRENT consultant handing the consult over
     * to a different doctor with a reason. Handing it to himself is not a
     * handover, and nobody else may take it.
     */
    private void requireReassigner(Consultation consultation, Staff newConsultant, String reason) {
        if (isCoordinator(consultation)) {
            return;
        }
        UUID caller = roleValidator.getCurrentUserId();
        Staff current = consultation.getConsultant();
        UUID currentUserId = current != null && current.getUser() != null ? current.getUser().getId() : null;
        UUID newUserId = newConsultant.getUser() != null ? newConsultant.getUser().getId() : null;
        boolean handover = caller != null && caller.equals(currentUserId)
            && newUserId != null && !caller.equals(newUserId)
            && reason != null && !reason.isBlank();
        if (!handover) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw("consultation.reassign.notAllowed"));
        }
    }

    /** The actor check of updateConsultation, one rule per kind of field it writes. */
    private void requireUpdater(Consultation consultation, boolean changesConsultant, boolean changesClinical, boolean changesSchedule) {
        if (changesConsultant) {
            requireCoordinator(consultation);
        }
        if (changesClinical) {
            requireAssignedConsultant(consultation);
        } else if (changesSchedule) {
            requireAssignedConsultantOrCoordinator(consultation);
        }
    }

    private void requireAssignedConsultantOrCoordinator(Consultation consultation) {
        if (!isCoordinator(consultation)) {
            requireAssignedConsultant(consultation);
        }
    }

    /**
     * QA D716: cancelling withdraws the request, so it is the requester's call
     * (or a verified super-admin's). A nurse could cancel a midwife's consult.
     * A consultant who will not do it declines instead.
     */
    private void requireRequesterOrSuperAdmin(Consultation consultation) {
        if (scopeResolver.isVerifiedSuperAdmin()) {
            return;
        }
        UUID caller = roleValidator.getCurrentUserId();
        Staff requester = consultation.getRequestingProvider();
        UUID requesterUserId = requester != null && requester.getUser() != null ? requester.getUser().getId() : null;
        if (caller == null || !caller.equals(requesterUserId)) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw("consultation.cancel.notRequester"));
        }
    }

    /** The staff row of {@code identifier} (a staff id or a user id) AT {@code hospitalId}, never elsewhere. */
    private Optional<Staff> resolveStaffAt(UUID identifier, UUID hospitalId) {
        if (identifier == null || hospitalId == null) {
            return Optional.empty();
        }
        Optional<Staff> byStaffId = staffRepository.findById(identifier)
            .filter(st -> st.getHospital() != null && hospitalId.equals(st.getHospital().getId()));
        return byStaffId.isPresent() ? byStaffId : staffRepository.findByUserIdAndHospitalId(identifier, hospitalId);
    }

    private LocalDateTime calculateSlaDueBy(ConsultationUrgency urgency) {
        LocalDateTime now = LocalDateTime.now(clock);
        return switch (urgency) {
            case STAT, EMERGENCY -> now.plusHours(2);
            case URGENT -> now.plusHours(24);
            case ROUTINE -> now.plusDays(7);
        };
    }

    private Staff resolveRequestingProvider(UUID identifier, UUID hospitalId) {
        return resolveStaff(identifier, hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("consultation.requestingProvider.notFound", identifier));
    }

    /**
     * The hospital a read is allowed to see, for an OPTIONAL caller-supplied id.
     *
     * <p>A super-admin in global view may read across tenants, and may narrow to
     * one by passing an id. Everyone else is pinned to their active hospital and
     * the parameter is ignored — a caller-supplied tenant id is a claim, not a
     * scope. Returns null only for the cross-tenant case.
     *
     * <p>Note the super-admin signal here is {@code ctx.isSuperAdmin()}, which
     * JwtTokenProvider sets from the JWT claim OR a ROLE_SUPER_ADMIN authority,
     * and which the OIDC resolver sets from authorities alone. It is therefore
     * authority-derived on both paths, whatever the older comment on
     * getAllConsultations claims.
     */
    private UUID resolveReadScope(UUID requestedHospitalId) {
        HospitalContext ctx = HospitalContextHolder.getContextOrEmpty();
        boolean superAdminGlobal = ctx.isSuperAdmin() && !ctx.isHeaderOverridden();
        return superAdminGlobal ? requestedHospitalId : roleValidator.requireActiveHospitalId();
    }

    /**
     * The hospital a read is allowed to see, for a REQUIRED path-supplied id.
     *
     * <p>Mirrors {@code ImagingReportServiceImpl.requireReadableHospital}: a
     * mismatch is refused rather than silently rewritten, because the caller
     * named the tenant explicitly and answering with a different one's data
     * would be a wrong answer rather than a narrowed one.
     */
    private UUID requireReadableHospital(UUID requestedHospitalId) {
        UUID scope = roleValidator.requireActiveHospitalId();
        if (scope == null) {
            if (requestedHospitalId == null) {
                throw new BusinessException("consultation.hospitalRequired");
            }
            return requestedHospitalId;
        }
        if (requestedHospitalId != null && !scope.equals(requestedHospitalId)) {
            throw new AccessDeniedException("Consultations can only be listed for your active hospital.");
        }
        return scope;
    }

    /**
     * Record a super-admin's cross-tenant read. A null scope is the only way a
     * read leaves its tenant, so it is the only thing worth tracing here.
     *
     * <p>This does NOT trace a rejected foreign-tenant request from an ordinary
     * caller: CrossTenantReadAudit returns early unless the principal is a
     * super-admin, so that case needs a different mechanism. Recorded as
     * standing debt rather than bent into this one.
     */
    private void auditIfCrossTenant(UUID scope, String viewLabel, int rowsReturned) {
        if (scope == null) {
            crossTenantReadAudit.recordCrossTenantRead("CONSULTATION", viewLabel, rowsReturned);
        }
    }

    private Optional<Staff> resolveStaff(UUID identifier, UUID hospitalId) {
        Optional<Staff> byStaffId = staffRepository.findById(identifier);
        if (byStaffId.isPresent()) {
            return byStaffId;
        }

        return com.example.hms.service.support.StaffRecords.at(staffRepository, identifier, hospitalId);
    }

    private ConsultationResponseDTO toResponseDTO(Consultation consultation) {
        // Defensive lazy reads. Each association is initialised via `safeInit`
        // so that a dangling FK (parent row hard-deleted while the consultation
        // still references it) returns null instead of letting Hibernate throw
        // EntityNotFoundException — which would 500 the entire list response
        // via GlobalExceptionHandler.handleEntityNotFound.
        UUID consultationId = consultation.getId();
        Patient patient   = safeInit(consultation.getPatient(),            ENTITY, consultationId, "patient");
        Hospital hospital = safeInit(consultation.getHospital(),           ENTITY, consultationId, "hospital");
        Staff requester   = safeInit(consultation.getRequestingProvider(), ENTITY, consultationId, "requestingProvider");
        Staff consultant  = safeInit(consultation.getConsultant(),         ENTITY, consultationId, "consultant");
        Encounter encounter = safeInit(consultation.getEncounter(),        ENTITY, consultationId, "encounter");

        UUID hospitalId = hospital != null ? hospital.getId() : null;
        String patientMrn = null;
        if (patient != null && hospitalId != null) {
            try {
                patientMrn = patient.getMrnForHospital(hospitalId);
            } catch (EntityNotFoundException | JpaObjectRetrievalFailureException e) {
                // hospitalRegistrations is LAZY — a dangling registration FK
                // would land here. MRN simply degrades to null.
                log.warn("⚠️ Consultation({}) patient {} has dangling hospitalRegistration FK; MRN unavailable.",
                    consultationId, patient.getId());
            }
        }

        // The same rules the write endpoints apply, so the list offers exactly what they accept.
        boolean coordinates = isCoordinator(consultation);
        UUID viewer = roleValidator.getCurrentUserId();
        boolean isConsultant = viewer != null && consultant != null && consultant.getUser() != null
            && viewer.equals(consultant.getUser().getId());

        return ConsultationResponseDTO.builder()
            .id(consultationId)
            .authorUserId(consultation.getRequestingProvider() != null && consultation.getRequestingProvider().getUser() != null
                ? consultation.getRequestingProvider().getUser().getId() : null)
            .patientId(patient != null ? patient.getId() : null)
            .patientName(patient != null ? patient.getFullName() : null)
            .patientMrn(patientMrn)
            .hospitalId(hospitalId)
            .hospitalName(hospital != null ? hospital.getName() : null)
            .requestingProviderId(requester != null ? requester.getId() : null)
            .requestingProviderName(requester != null ? requester.getFullName() : null)
            .consultantId(consultant != null ? consultant.getId() : null)
            .consultantName(consultant != null ? consultant.getFullName() : null)
            .viewerMayAssign(coordinates && ownsRole("DOCTOR", "NURSE", "MIDWIFE"))
            .viewerMaySchedule((coordinates || isConsultant) && ownsRole("DOCTOR"))
            .viewerIsConsultant(isConsultant && ownsRole("DOCTOR"))
            .encounterId(encounter != null ? encounter.getId() : null)
            .consultationType(consultation.getConsultationType())
            .specialtyRequested(consultation.getSpecialtyRequested())
            .reasonForConsult(consultation.getReasonForConsult())
            .clinicalQuestion(consultation.getClinicalQuestion())
            .relevantHistory(consultation.getRelevantHistory())
            .currentMedications(consultation.getCurrentMedications())
            .urgency(consultation.getUrgency())
            .status(consultation.getStatus())
            .requestedAt(consultation.getRequestedAt())
            .acknowledgedAt(consultation.getAcknowledgedAt())
            .scheduledAt(consultation.getScheduledAt())
            .completedAt(consultation.getCompletedAt())
            .cancelledAt(consultation.getCancelledAt())
            .cancellationReason(consultation.getCancellationReason())
            .consultantNote(consultation.getConsultantNote())
            .recommendations(consultation.getRecommendations())
            .followUpRequired(consultation.getFollowUpRequired())
            .followUpInstructions(consultation.getFollowUpInstructions())
            .slaDueBy(consultation.getSlaDueBy())
            .isCurbside(consultation.getIsCurbside())
            .assignedAt(consultation.getAssignedAt())
            .assignedById(consultation.getAssignedById())
            .startedAt(consultation.getStartedAt())
            .declinedAt(consultation.getDeclinedAt())
            .declineReason(consultation.getDeclineReason())
            .createdAt(consultation.getCreatedAt())
            .updatedAt(consultation.getUpdatedAt())
            .build();
    }

    /**
     * Safely initialise a Hibernate lazy proxy. Returns {@code null} when the
     * referenced row was hard-deleted while this row still references it
     * (dangling FK) instead of letting {@link EntityNotFoundException} /
     * {@link JpaObjectRetrievalFailureException} propagate out — which would
     * otherwise be mapped to HTTP 500 by
     * {@code GlobalExceptionHandler.handleEntityNotFound} and break the whole
     * list response over a single bad row.
     */
    private static <T> T safeInit(T proxyOrEntity, String parentEntity, Object parentId, String association) {
        if (proxyOrEntity == null) return null;
        try {
            Hibernate.initialize(proxyOrEntity);
            return proxyOrEntity;
        } catch (EntityNotFoundException | JpaObjectRetrievalFailureException e) {
            log.warn("⚠️ {}({}) has a dangling FK on '{}' — referenced row was deleted. " +
                     "Returning null for this association; DB cleanup required.",
                     parentEntity, parentId, association);
            return null;
        }
    }

    /**
     * The encounter an order or consultation is filed against must be this
     * patient's, at this hospital. The lookup is a bare {@code findById}, so
     * another hospital's (or another patient's) encounter used to be attached;
     * it now answers exactly as an encounter id that matches no row.
     */
    private static boolean belongsTo(Encounter encounter, Patient patient, Hospital hospital) {
        return encounter.getHospital() != null && encounter.getPatient() != null
            && encounter.getHospital().getId().equals(hospital.getId())
            && encounter.getPatient().getId().equals(patient.getId());
    }
}
