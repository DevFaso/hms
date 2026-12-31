package com.example.hms.service.impl;

import com.example.hms.service.recordaccess.RestrictedVisitScope;
import com.example.hms.enums.ObgynReferralStatus;
import com.example.hms.enums.ObgynReferralUrgency;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.ObgynReferralMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.model.referral.ObgynReferral;
import com.example.hms.model.referral.ObgynReferralMessage;
import com.example.hms.model.referral.ReferralAttachment;
import com.example.hms.payload.dto.referral.ObgynReferralAcknowledgeRequestDTO;
import com.example.hms.payload.dto.referral.ObgynReferralCancelRequestDTO;
import com.example.hms.payload.dto.referral.ObgynReferralCompletionRequestDTO;
import com.example.hms.payload.dto.referral.ObgynReferralCreateRequestDTO;
import com.example.hms.payload.dto.referral.ObgynReferralMessageDTO;
import com.example.hms.payload.dto.referral.ObgynReferralMessageRequestDTO;
import com.example.hms.payload.dto.referral.ObgynReferralResponseDTO;
import com.example.hms.payload.dto.referral.ReferralAttachmentUploadDTO;
import com.example.hms.payload.dto.referral.ReferralStatusSummaryDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.ObgynReferralMessageRepository;
import com.example.hms.repository.ObgynReferralRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.service.ObgynReferralService;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import com.example.hms.service.recordaccess.RecordAccessPolicy;
import java.util.Set;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;

@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class ObgynReferralServiceImpl implements ObgynReferralService {

    private static final String PATIENT_NOT_FOUND_WITH_ID = "patient.notFoundWithId";
    private static final String HOSPITAL_NOT_FOUND_WITH_ID = "hospital.notFoundWithId";
    private static final String USER_NOT_FOUND_WITH_USERNAME = "user.notFoundByUsername";
    private static final String USER_NOT_FOUND_WITH_ID = "user.notFoundWithId";
    private static final String REFERRAL_NOT_FOUND_WITH_ID = "obgynReferral.notFoundWithId";
    private static final String REFERRAL_ALREADY_CLOSED = "obgynReferral.closed";
    private static final int AWAITING_PAGE_CAP = 50;
    private static final Set<String> AWAITING_QUEUE_READERS = Set.of("ROLE_DOCTOR");
    private static final Set<String> AWAITING_OWN_READERS = Set.of("ROLE_MIDWIFE");

    private final ObgynReferralRepository referralRepository;
    private final ObgynReferralMessageRepository messageRepository;
    private final PatientRepository patientRepository;
    private final com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;
    private final HospitalRepository hospitalRepository;
    private final UserRepository userRepository;
    private final com.example.hms.repository.StaffRepository staffRepository;
    private final ObgynReferralMapper referralMapper;
    private final ObjectMapper objectMapper;
    private final RecordAccessPolicy recordAccessPolicy;
    private final CrossHospitalReachRecorder reachRecorder;
    /** QA D1538 review: audits an obstetric rule skipped for an emergency. */
    private final com.example.hms.service.support.ObstetricRuleSkipRecorder skipRecorder;
    /** QA r126 A-05: closing a referral tells the midwife who sent it. */
    private final com.example.hms.service.notification.ReferralNotices notices;

    @Override
    public ObgynReferralResponseDTO createReferral(ObgynReferralCreateRequestDTO request, String username) {
        Patient patient = patientRepository.findById(request.getPatientId())
            .orElseThrow(() -> new ResourceNotFoundException(PATIENT_NOT_FOUND_WITH_ID, request.getPatientId()));

        Hospital hospital = hospitalRepository.findClinicalById(request.getHospitalId())
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_WITH_ID, request.getHospitalId()));
        // QA r5 tenancy sweep: the referral is written at the caller's acting hospital.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(hospital, HOSPITAL_NOT_FOUND_WITH_ID, request.getHospitalId());
        // QA D401: the patient must be registered at the hospital the row is written in.
        patientRegistrationGuard.requireRegisteredAt(patient.getId(), hospital.getId());

        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(patient);
        // QA D1538 (round 40): every care context (antenatal, intrapartum, postpartum) is a
        // pregnancy episode, so the maternity rule applies (ObstetricEligibility), refused on
        // patientId. An URGENT referral is an emergency, which the rule never refuses; one placed for
        // a patient the rule would refuse is flagged for review and the skip audited.
        boolean ruleSkipped = com.example.hms.utility.ObstetricEligibility.requireObstetricEligible(patient, "patientId",
            request.getUrgency() == com.example.hms.enums.ObgynReferralUrgency.URGENT);
        User midwife = resolveUserByUsername(username);
        // QA r127 A-02: the urgency never depends on an attachment. A priority or urgent referral was refused
        // without one, and no screen can attach a file: the urgent obstetric referral could not be sent at all.
        // The rule had no stated purpose; attachments stay optional at every urgency.

        ObgynReferral referral = ObgynReferral.builder()
            .patient(patient)
            .hospital(hospital)
            .midwife(midwife)
            .gestationalAgeWeeks(request.getGestationalAgeWeeks())
            .careContext(request.getCareContext())
            .referralReason(request.getReferralReason())
            .clinicalIndication(request.getClinicalIndication())
            .urgency(request.getUrgency())
            .historySummary(request.getHistorySummary())
            .ongoingMidwiferyCare(request.isOngoingMidwiferyCare())
            .transferType(request.getTransferType())
            .status(ObgynReferralStatus.SUBMITTED)
            .obstetricRuleSkipped(ruleSkipped)
            .slaDueAt(calculateSlaDueAt(request.getUrgency()))
            .patientContactSnapshot(buildPatientSnapshot(patient, hospital))
            .midwifeContactSnapshot(buildUserSnapshot(midwife))
            .createdBy(username)
            .updatedBy(username)
            .build();

        applyAttachments(referral, request.getAttachments(), midwife);

        ObgynReferral saved = referralRepository.save(referral);
        if (ruleSkipped) {
            skipRecorder.record(patient, String.valueOf(request.getUrgency()), com.example.hms.service.support.ObstetricRuleSkipRecorder.ENTITY_REFERRAL, saved.getId(), hospital.getId());
        }
        // QA r127 A-02: the doctors who can take it on are told, as the general referral's receiver is.
        int told = notices.obstetricSubmitted(hospital.getId(), saved.getId(),
            saved.getUrgency() == null || saved.getUrgency() == ObgynReferralUrgency.ROUTINE, username);
        if (told == 0) {
            log.warn("OB-GYN referral {} has nobody to notify at its hospital", saved.getId());
        }
        log.info("Created OB-GYN referral {} for patient {}", saved.getId(), patient.getId());
        return referralMapper.toResponseDTO(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public ObgynReferralResponseDTO getReferral(UUID referralId) {
        ObgynReferral referral = findReferral(referralId);
        return referralMapper.toResponseDTO(referral);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<ObgynReferralResponseDTO> getReferralsForPatient(UUID patientId, Pageable pageable) {
        // E9 #59d — OB/GYN referrals follow the patient across the readable
        // hospitals when the caller acts in one (keyed on the referring hospital).
        HospitalContext ctx = HospitalContextHolder.getContextOrEmpty();
        // A request with no hospital to act at is refused here; it never falls through to the unscoped read.
        UUID actingHospitalId = com.example.hms.security.tenant.TenantOwnership.actingHospitalIdOrNullForGlobalOrOwnPatient();
        if (actingHospitalId == null) {
            return referralRepository.findByPatient_Id(patientId, pageable)
                .map(referralMapper::toResponseDTO);
        }
        UUID requesterUserId = ctx.getPrincipalUserId();
        Set<UUID> readable = recordAccessPolicy.readableHospitalIds(requesterUserId, patientId, actingHospitalId);
        // A referral written in a visit follows that visit's restriction, in the query.
        RestrictedVisitScope restricted =
            RestrictedVisitScope.of(recordAccessPolicy.withheldVisits(requesterUserId, patientId, actingHospitalId));
        Page<ObgynReferral> rows = restricted.isEmpty()
            ? referralRepository.findByPatient_IdAndHospital_IdIn(patientId, readable, pageable)
            : referralRepository.findByPatientAcrossHospitalsOutsideVisits(
                patientId, readable, restricted.visitIdsForQuery(), pageable);
        reachRecorder.recordReach(patientId, actingHospitalId, requesterUserId, null,
            CrossHospitalReachRecorder.reachOf(rows.getContent().stream().map(r -> CrossHospitalReachRecorder.hospitalIdOf(r.getHospital())).toList(), actingHospitalId),
            "Cross-hospital OB/GYN referral read on the treatment relationship");
        return rows.map(referralMapper::toResponseDTO);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<ObgynReferralResponseDTO> getReferralsForHospital(UUID hospitalId, Pageable pageable) {
        return referralRepository.findByHospital_Id(hospitalId, pageable)
            .map(referralMapper::toResponseDTO);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<ObgynReferralResponseDTO> getReferralsForObgyn(UUID obgynUserId, Pageable pageable) {
        // An obstetrician's worklist is the acting hospital's: the referrals assigned to the same person at
        // another hospital are that hospital's. A verified super-admin in global view reads them all.
        UUID actingHospitalId = com.example.hms.security.tenant.TenantOwnership.actingHospitalIdOrNullForGlobal();
        Page<ObgynReferral> assigned = actingHospitalId == null
            ? referralRepository.findByObgyn_Id(obgynUserId, pageable)
            : referralRepository.findByObgyn_IdAndHospital_Id(obgynUserId, actingHospitalId, pageable);
        return assigned.map(referralMapper::toResponseDTO);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<ObgynReferralResponseDTO> getReferralsAwaitingObgyn(Pageable pageable) {
        // QA r127 A-02: a referral names its obstetrician only once a doctor acknowledges it, so a new one was in
        // nobody's "assigned to me" list. This is the acting hospital's queue of referrals no doctor has taken yet.
        // Who reads what, as the general referrals do (received: the doctors; sent: their sender):
        //  - a doctor of the hospital the request acts at reads the queue, since any of them may acknowledge;
        //  - a midwife there reads the ones she sent and still waits on;
        //  - anybody else, and a view with no hospital, reads nothing.
        // The order is the queue's own (most pressing first) and the page is capped, whatever the request asks.
        UUID actingHospitalId = com.example.hms.security.tenant.TenantOwnership.actingHospitalIdOrNullForGlobal();
        Pageable queue = org.springframework.data.domain.PageRequest.of(
            pageable == null || pageable.isUnpaged() ? 0 : pageable.getPageNumber(),
            pageable == null || pageable.isUnpaged() ? AWAITING_PAGE_CAP : Math.min(pageable.getPageSize(), AWAITING_PAGE_CAP),
            org.springframework.data.domain.Sort.by("slaDueAt").ascending().and(org.springframework.data.domain.Sort.by("id")));
        if (actingHospitalId == null) {
            return Page.empty(queue);
        }
        org.springframework.security.core.Authentication caller =
            org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        Page<ObgynReferral> rows;
        if (com.example.hms.security.ClinicalActor.holdsOwnRoleWhereTheRequestActs(caller, AWAITING_QUEUE_READERS)) {
            rows = referralRepository.findByHospital_IdAndStatus(actingHospitalId, ObgynReferralStatus.SUBMITTED, queue);
        } else if (com.example.hms.security.ClinicalActor.holdsOwnRoleWhereTheRequestActs(caller, AWAITING_OWN_READERS)) {
            UUID callerId = com.example.hms.security.CallerIdentity.currentUserId();
            if (callerId == null) {
                return Page.empty(queue);
            }
            rows = referralRepository.findByHospital_IdAndStatusAndMidwife_Id(
                actingHospitalId, ObgynReferralStatus.SUBMITTED, callerId, queue);
        } else {
            return Page.empty(queue);
        }
        return rows.map(this::toQueueRow);
    }

    /**
     * A row of the queue: what the list shows and the referral's own text. The message thread, the attached
     * files, the letter and the date of birth are read on the referral itself, by its id.
     */
    private ObgynReferralResponseDTO toQueueRow(ObgynReferral referral) {
        ObgynReferralResponseDTO row = referralMapper.toResponseDTO(referral);
        if (row == null) {
            return null;
        }
        row.setMessages(List.of());
        row.setAttachments(List.of());
        row.setLetterStoragePath(null);
        if (row.getPatient() != null) {
            row.getPatient().setDateOfBirth(null);
        }
        return row;
    }

    @Override
    public ObgynReferralResponseDTO acknowledgeReferral(
        UUID referralId,
        ObgynReferralAcknowledgeRequestDTO request,
        String username
    ) {
        ObgynReferral referral = lockReferral(referralId);

        if (request.getObgynUserId() == null) {
            throw new FieldBusinessException("obgynUserId", "obgynReferral.acknowledge.obgynRequired");
        }

        // r81: the obstetrician named is an active staff member of the referral's hospital;
        // anyone else answers as an unknown user.
        // Review of #1739: and still so under the staff row's lock, read fresh (deactivation takes the same lock).
        UUID referralHospitalId = referral.getHospital() != null ? referral.getHospital().getId() : null;
        com.example.hms.model.Staff obgynStaff = referralHospitalId == null ? null : staffRepository
            .findByUserIdAndHospitalId(request.getObgynUserId(), referralHospitalId)
            .filter(com.example.hms.service.support.ActivePractitionerGuard::isActive)
            .orElse(null);
        if (obgynStaff == null || !com.example.hms.service.support.ActivePractitionerGuard.servesNowUnderLock(staffRepository, obgynStaff.getId(), referralHospitalId)) {
            throw new ResourceNotFoundException(USER_NOT_FOUND_WITH_ID, request.getObgynUserId());
        }
        User assignedObgyn = userRepository.findByIdWithRolesAndProfiles(request.getObgynUserId())
            .orElseThrow(() -> new ResourceNotFoundException(USER_NOT_FOUND_WITH_ID, request.getObgynUserId()));

        referral.acknowledge(request.getPlanSummary(), assignedObgyn);
        referral.setUpdatedBy(username);

        log.info("Referral {} acknowledged by {}", referralId, assignedObgyn.getUsername());
        return referralMapper.toResponseDTO(referral);
    }

    @Override
    public ObgynReferralResponseDTO startReferral(UUID referralId, String username) {
        ObgynReferral referral = lockReferral(referralId);
        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(referral.getPatient());
        referral.start();
        referral.setUpdatedBy(username);

        log.info("Referral {} started by {}", referralId, username);
        return referralMapper.toResponseDTO(referral);
    }

    @Override
    public ObgynReferralResponseDTO completeReferral(
        UUID referralId,
        ObgynReferralCompletionRequestDTO request,
        String username
    ) {
        ObgynReferral referral = lockReferral(referralId);
        referral.complete(request.getPlanSummary(), request.isUpdateCareTeam());
        referral.setUpdatedBy(username);
        UUID site = referral.getHospital() == null ? null : referral.getHospital().getId();
        if (site != null && referral.getMidwife() != null) {
            staffRepository.findByUserIdAndHospitalId(referral.getMidwife().getId(), site)
                .ifPresent(midwife -> notices.obstetricClosed(midwife, site, referral.getId(), username));
        }

        log.info("Referral {} marked complete by {}", referralId, username);
        return referralMapper.toResponseDTO(referral);
    }

    @Override
    public ObgynReferralResponseDTO cancelReferral(
        UUID referralId,
        ObgynReferralCancelRequestDTO request,
        String username
    ) {
        ObgynReferral referral = lockReferral(referralId);
        requireReferringMidwife(referral);
        // QA D1098: the DTO's @NotBlank holds at the edge; any other caller states why too.
        referral.cancel(com.example.hms.service.support.CancelledOrders.requireCancelReason(
            request == null ? null : request.getReason(), "reason"));
        referral.setUpdatedBy(username);

        log.info("Referral {} cancelled by {}", referralId, username);
        return referralMapper.toResponseDTO(referral);
    }

    @Override
    public ObgynReferralMessageDTO addMessage(
        UUID referralId,
        ObgynReferralMessageRequestDTO request,
        String username
    ) {
        ObgynReferral referral = lockReferral(referralId);
        ensureNotCancelled(referral);

        User sender = resolveUserByUsername(username);

        List<ObgynReferralMessageDTO.MessageAttachmentDTO> attachmentPayload =
            mapMessageAttachmentPayload(request.getAttachments());

        ObgynReferralMessage message = ObgynReferralMessage.builder()
            .referral(referral)
            .sender(sender)
            .body(request.getBody())
            .attachmentsJson(referralMapper.serializeMessageAttachments(attachmentPayload))
            .build();

        ObgynReferralMessage saved = messageRepository.save(message);
        referral.addMessage(saved);

        log.debug("Referral {} new message persisted by {}", referralId, username);
        return referralMapper.toMessageDTO(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ObgynReferralMessageDTO> getMessages(UUID referralId) {
        findReferral(referralId); // ensure referral exists
        return messageRepository.findByReferral_IdOrderBySentAtAsc(referralId).stream()
            .map(referralMapper::toMessageDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ReferralStatusSummaryDTO getStatusSummary() {
        LocalDateTime now = LocalDateTime.now();
        // The summary is the acting hospital's: each hospital counts its own referrals. A verified
        // super-admin in global view (no acting hospital) reads the platform's totals.
        UUID actingHospitalId = com.example.hms.security.tenant.TenantOwnership.actingHospitalIdOrNullForGlobal();

        long submitted = countInStatus(ObgynReferralStatus.SUBMITTED, actingHospitalId);
        long acknowledged = countInStatus(ObgynReferralStatus.ACKNOWLEDGED, actingHospitalId);
        long inProgress = countInStatus(ObgynReferralStatus.IN_PROGRESS, actingHospitalId);
        long completed = countInStatus(ObgynReferralStatus.COMPLETED, actingHospitalId);
        long cancelled = countInStatus(ObgynReferralStatus.CANCELLED, actingHospitalId);
        long overdue = countOverdue(ObgynReferralStatus.SUBMITTED, actingHospitalId, now)
            + countOverdue(ObgynReferralStatus.ACKNOWLEDGED, actingHospitalId, now);

        return ReferralStatusSummaryDTO.builder()
            .submitted(submitted)
            .acknowledged(acknowledged)
            .inProgress(inProgress)
            .completed(completed)
            .cancelled(cancelled)
            .overdue(overdue)
            .build();
    }

    private long countInStatus(ObgynReferralStatus status, UUID actingHospitalId) {
        return actingHospitalId == null
            ? referralRepository.countByStatus(status)
            : referralRepository.countByStatusAndHospital_Id(status, actingHospitalId);
    }

    private long countOverdue(ObgynReferralStatus status, UUID actingHospitalId, LocalDateTime now) {
        return actingHospitalId == null
            ? referralRepository.countByStatusAndSlaDueAtBefore(status, now)
            : referralRepository.countByStatusAndHospital_IdAndSlaDueAtBefore(status, actingHospitalId, now);
    }

    /**
     * The referral for a transition: its row is locked first, so the status the transition checks is the one no
     * other request can change before this one commits. In a request the lock query is the first read of the
     * row; {@link #findReferral} then answers with that same locked copy and applies the hospital check.
     */
    private ObgynReferral lockReferral(UUID referralId) {
        referralRepository.findByIdForUpdate(referralId);
        return findReferral(referralId);
    }

    private ObgynReferral findReferral(UUID referralId) {
        ObgynReferral referral = referralRepository.findById(referralId)
            .orElseThrow(() -> new ResourceNotFoundException(REFERRAL_NOT_FOUND_WITH_ID, referralId));
        // QA r5 tenancy sweep: an OB/GYN referral lives inside one hospital; another
        // hospital's referral answers as unknown, for every write and the by-id read.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(referral.getHospital(), REFERRAL_NOT_FOUND_WITH_ID, referralId);
        return referral;
    }

    /**
     * QA D930 class: a referral is cancelled by the midwife who wrote it (or a
     * verified super-admin in global view), never by any colleague at the
     * hospital. The referral was resolved in the caller's hospital first, so
     * the refusal discloses nothing.
     */
    private void requireReferringMidwife(ObgynReferral referral) {
        if (com.example.hms.security.CallerIdentity.isGlobalSuperAdmin()) {
            return;
        }
        java.util.UUID caller = com.example.hms.security.CallerIdentity.currentUserId();
        User midwife = referral.getMidwife();
        if (caller == null || midwife == null || !caller.equals(midwife.getId())) {
            throw new com.example.hms.exception.ClientSafeAccessDeniedException(
                com.example.hms.utility.MessageUtil.resolveOrRaw("generalReferral.cancel.referrerOnly"));
        }
    }

    private User resolveUserByUsername(String username) {
        return userRepository.findByUsername(username)
            .orElseThrow(() -> new ResourceNotFoundException(USER_NOT_FOUND_WITH_USERNAME, username));
    }

    private void ensureNotCancelled(ObgynReferral referral) {
        if (referral.getStatus() == ObgynReferralStatus.CANCELLED) {
            throw new BusinessException(REFERRAL_ALREADY_CLOSED);
        }
    }

    private LocalDateTime calculateSlaDueAt(ObgynReferralUrgency urgency) {
        LocalDateTime now = LocalDateTime.now();
        return switch (urgency) {
            case URGENT -> now.plusHours(6);
            case PRIORITY -> now.plusHours(24);
            case ROUTINE -> now.plusHours(72);
        };
    }

    private void applyAttachments(
        ObgynReferral referral,
        List<ReferralAttachmentUploadDTO> uploads,
        User uploader
    ) {
        if (CollectionUtils.isEmpty(uploads)) {
            return;
        }

        uploads.stream()
            .filter(Objects::nonNull)
            .forEach(upload -> {
                ReferralAttachment attachment = ReferralAttachment.builder()
                    .storageKey(upload.getTempFileId())
                    .displayName(StringUtils.hasText(upload.getDisplayName())
                        ? upload.getDisplayName()
                        : upload.getTempFileId())
                    .category(upload.getCategory())
                    .contentType(upload.getContentType())
                    .sizeBytes(upload.getSizeBytes())
                    .uploadedBy(uploader)
                    .build();
                referral.addAttachment(attachment);
            });
    }

    private String buildPatientSnapshot(Patient patient, Hospital hospital) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("id", patient.getId());
        snapshot.put("mrn", hospital != null ? patient.getMrnForHospital(hospital.getId()) : null);
        snapshot.put("firstName", patient.getFirstName());
        snapshot.put("middleName", patient.getMiddleName());
        snapshot.put("lastName", patient.getLastName());
        snapshot.put("dateOfBirth", patient.getDateOfBirth());
        snapshot.put("phone", patient.getPhoneNumberPrimary());
        snapshot.put("email", patient.getEmail());
        snapshot.put("hospitalId", hospital != null ? hospital.getId() : null);
        return toJson(snapshot);
    }

    private String buildUserSnapshot(User user) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("id", user.getId());
        snapshot.put("username", user.getUsername());
        snapshot.put("firstName", user.getFirstName());
        snapshot.put("lastName", user.getLastName());
        snapshot.put("phone", user.getPhoneNumber());
        snapshot.put("primaryRole", user.getUserRoles().stream()
            .map(link -> link.getRole() != null ? link.getRole().getCode() : null)
            .filter(StringUtils::hasText)
            .findFirst()
            .orElse(null));
        return toJson(snapshot);
    }

    private String toJson(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JacksonException e) {
            throw new IllegalStateException("Unable to serialize referral snapshot", e);
        }
    }

    private List<ObgynReferralMessageDTO.MessageAttachmentDTO> mapMessageAttachmentPayload(
        List<ObgynReferralMessageRequestDTO.MessageAttachmentDTO> attachments
    ) {
        if (CollectionUtils.isEmpty(attachments)) {
            return List.of();
        }

        return attachments.stream()
            .filter(Objects::nonNull)
            .map(attachment -> ObgynReferralMessageDTO.MessageAttachmentDTO.builder()
                .storageKey(attachment.getTempFileId())
                .displayName(attachment.getDisplayName())
                .contentType(attachment.getContentType())
                .sizeBytes(attachment.getSizeBytes())
                .build())
            .toList();
    }
}
