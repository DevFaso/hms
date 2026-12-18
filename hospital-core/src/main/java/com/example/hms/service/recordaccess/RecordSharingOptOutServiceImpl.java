package com.example.hms.service.recordaccess;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.exception.ConflictException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientRecordSharingOptOut;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.recordaccess.RecordSharingOptOutDTO;
import com.example.hms.repository.PatientRecordSharingOptOutRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.utility.TransactionCallbacks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class RecordSharingOptOutServiceImpl implements RecordSharingOptOutService {

    private static final Logger log = LoggerFactory.getLogger(RecordSharingOptOutServiceImpl.class);
    private static final String MSG_PATIENT_NOT_FOUND = "patient.notfound";

    private final PatientRecordSharingOptOutRepository optOutRepository;
    private final PatientRepository patientRepository;
    private final AuditEventLogService auditEventLogService;
    private final MessageSource messageSource;
    /** Whose record it is; set by the application, and by the tests that build the service by hand. */
    private com.example.hms.service.support.PatientOrganisationBoundary organisationBoundary;

    @org.springframework.beans.factory.annotation.Autowired
    void setOrganisationBoundary(com.example.hms.service.support.PatientOrganisationBoundary organisationBoundary) {
        this.organisationBoundary = organisationBoundary;
    }

    public RecordSharingOptOutServiceImpl(PatientRecordSharingOptOutRepository optOutRepository,
                                          PatientRepository patientRepository,
                                          AuditEventLogService auditEventLogService,
                                          MessageSource messageSource) {
        this.optOutRepository = optOutRepository;
        this.patientRepository = patientRepository;
        this.auditEventLogService = auditEventLogService;
        this.messageSource = messageSource;
    }

    @Override
    @Transactional(readOnly = true)
    public RecordSharingOptOutDTO status(UUID patientId, UUID actorUserId, Locale locale) {
        requirePatient(patientId, actorUserId);
        return optOutRepository.findFirstByPatient_IdAndRevokedAtIsNullOrderByOptedOutAtDesc(patientId)
            .map(row -> toDto(patientId, row))
            .orElseGet(() -> RecordSharingOptOutDTO.none(patientId));
    }

    @Override
    @Transactional
    public RecordSharingOptOutDTO optOut(UUID patientId, String reason, UUID actorUserId, Locale locale) {
        // Closing sharing only narrows who reads the record: any hospital the patient is registered at records it.
        Patient patient = requirePatient(patientId, actorUserId);
        if (optOutRepository.existsByPatient_IdAndRevokedAtIsNull(patientId)) {
            throw new ConflictException(messageSource.getMessage(
                "recordaccess.optout.already", new Object[]{patientId}, locale));
        }
        PatientRecordSharingOptOut row = PatientRecordSharingOptOut.builder()
            .patient(patient)
            .optedOutAt(LocalDateTime.now())
            .reason(reason)
            .recordedByUserId(actorUserId)
            .build();
        row = optOutRepository.save(row);
        audit(patient, actorUserId, "Patient opted out of cross-hospital record sharing");
        log.info("[record-access] opt-out recorded for patient {}", patientId);
        return toDto(patientId, row);
    }

    @Override
    @Transactional
    public RecordSharingOptOutDTO revoke(UUID patientId, UUID actorUserId, Locale locale) {
        Patient patient = requireWriter(patientId, actorUserId);
        PatientRecordSharingOptOut row = optOutRepository
            .findFirstByPatient_IdAndRevokedAtIsNullOrderByOptedOutAtDesc(patientId)
            .orElseThrow(() -> new ConflictException(messageSource.getMessage(
                "recordaccess.optout.none", new Object[]{patientId}, locale)));
        row.setRevokedAt(LocalDateTime.now());
        row.setRevokedByUserId(actorUserId);
        row = optOutRepository.save(row);
        audit(patient, actorUserId, "Patient's cross-hospital record sharing opt-out revoked");
        log.info("[record-access] opt-out revoked for patient {}", patientId);
        return toDto(patientId, row);
    }

    @Override
    @Transactional
    public RecordSharingOptOutDTO revokeWithGuardian(UUID patientId, UUID actorUserId,
                                                     com.example.hms.enums.GuardianRelationship relationship,
                                                     com.example.hms.enums.IdentityDocumentType documentType,
                                                     String documentReference, Boolean minorCoApproved,
                                                     Locale locale) {
        Patient patient = requireWriter(patientId, actorUserId);
        PatientRecordSharingOptOut row = optOutRepository
            .findFirstByPatient_IdAndRevokedAtIsNullOrderByOptedOutAtDesc(patientId)
            .orElseThrow(() -> new ConflictException(messageSource.getMessage(
                "recordaccess.optout.none", new Object[]{patientId}, locale)));
        row.setRevokedAt(LocalDateTime.now());
        row.setRevokedByUserId(actorUserId);
        row.setReopenedGuardianRelationship(relationship);
        row.setReopenedGuardianDocumentType(documentType);
        row.setReopenedGuardianDocumentReference(documentReference == null ? null : documentReference.trim());
        row.setReopenedMinorCoApproved(minorCoApproved);
        row = optOutRepository.save(row);
        audit(patient, actorUserId, "Minor's cross-hospital record sharing re-opened at the desk with a parent or guardian",
            Map.of("patientId", patientId.toString(),
                "guardianRelationship", String.valueOf(relationship),
                "documentType", String.valueOf(documentType),
                "minorCoApproved", String.valueOf(minorCoApproved)));
        log.info("[record-access] opt-out revoked at the desk with a guardian for patient {}", patientId);
        return toDto(patientId, row);
    }

    /**
     * Who may reach this patient's consent row. A patient reaches their own; a
     * super-admin in global view reaches any; every staff role goes through the
     * tenant-scoped finder, which answers only for hospitals the actor is
     * assigned to AND the patient is registered at. Until #656 every path used
     * findByIdUnscoped, so a hospital admin at A could read, set and revoke the
     * opt-out of a patient known only to B - and since #600 removed the
     * cross-hospital-reads flag, a revoke re-opens that chart for real.
     * A refusal is 404, not 403: the row's existence is itself tenant data.
     */
    private Patient requirePatient(UUID patientId, UUID actorUserId) {
        return reach(patientId, actorUserId, false);
    }

    /**
     * As {@link #requirePatient}, to re-open sharing: the patient themself, a super-admin in global view, or staff
     * of a hospital of the record's home organisation. Staff of another organisation, where the patient is also
     * registered, get the answer for an unknown patient: re-opening widens who reads the record, which is the
     * patient's and their home's to decide.
     */
    private Patient requireWriter(UUID patientId, UUID actorUserId) {
        return reach(patientId, actorUserId, true);
    }

    private Patient reach(UUID patientId, UUID actorUserId, boolean write) {
        if (patientId == null) {
            throw new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patientId);
        }
        boolean globalView = HospitalContextHolder.getContext()
            .map(HospitalContext::isSuperAdmin)
            .orElse(false);
        boolean self = actorUserId != null && patientRepository.findByUserId(actorUserId)
            .map(own -> patientId.equals(own.getId()))
            .orElse(false);
        Optional<Patient> found = (globalView || self)
            ? patientRepository.findByIdUnscoped(patientId)
            : patientRepository.findById(patientId);
        Patient patient = found.orElseThrow(() -> new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patientId));
        if (write && !globalView && !self
            && (organisationBoundary == null || !organisationBoundary.actingHospitalIsHome(patientId))) {
            throw new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patientId);
        }
        return patient;
    }

    /**
     * After commit, so a rolled-back opt-out never leaves an audit row claiming
     * it happened; REQUIRES_NEW inside the audit service keeps a failed audit
     * from undoing the opt-out.
     */
    private void audit(Patient patient, UUID actorUserId, String description) {
        audit(patient, actorUserId, description, Map.of("patientId", patient.getId().toString()));
    }

    private void audit(Patient patient, UUID actorUserId, String description, Map<String, Object> details) {
        UUID patientId = patient.getId();
        // QA D533: the hospital the desk acts at, captured now (the callback
        // may run after the request context is gone); the audit service anchors
        // the row on the actor's assignment there and names the hospital.
        // QA D625: a PATIENT (patient-owned scope) has no pinned hospital and no
        // staff assignment, so the row was written with hospital_name=''. The
        // consent belongs to the patient's home hospital; name it here.
        UUID pinned = com.example.hms.security.tenant.ActingScopeResolver.pinnedHospitalIdOrNull();
        UUID actingHospitalId = pinned != null ? pinned : patient.getHospitalId();
        String hospitalName = hospitalNameOf(patient, actingHospitalId);
        TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                    .eventType(AuditEventType.CONSENT_UPDATE)
                    .status(AuditStatus.SUCCESS)
                    .userId(actorUserId)
                    .hospitalId(actingHospitalId)
                    .hospitalName(hospitalName)
                    .patientId(patientId)
                    .entityType("PATIENT_RECORD_SHARING_OPTOUT")
                    .resourceId(patientId.toString())
                    .eventDescription(description)
                    .details(details)
                    .build());
            } catch (RuntimeException ex) {
                log.warn("[record-access] audit emission failed for patient {}: {}", patientId, ex.getMessage());
            }
        });
    }

    /** The name of the hospital among the patient's registrations, or null when none matches. */
    private static String hospitalNameOf(Patient patient, UUID hospitalId) {
        if (hospitalId == null || patient.getHospitalRegistrations() == null) {
            return null;
        }
        return patient.getHospitalRegistrations().stream()
            .filter(r -> r.getHospital() != null && hospitalId.equals(r.getHospital().getId()))
            .map(r -> r.getHospital().getName())
            .filter(name -> name != null && !name.isBlank())
            .findFirst()
            .orElse(null);
    }

    private static RecordSharingOptOutDTO toDto(UUID patientId, PatientRecordSharingOptOut row) {
        return new RecordSharingOptOutDTO(patientId, row.isInForce(), row.getOptedOutAt(),
            row.getReason(), row.getRevokedAt());
    }
}
