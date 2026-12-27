package com.example.hms.service;

import java.util.Set;
import com.example.hms.service.recordaccess.RecordAccessPolicy;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.PatientChartUpdateMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.chart.PatientChartAttachment;
import com.example.hms.model.chart.PatientChartSectionEntry;
import com.example.hms.model.chart.PatientChartUpdate;
import com.example.hms.payload.dto.DoctorChartAttachmentDTO;
import com.example.hms.payload.dto.DoctorChartSectionDTO;
import com.example.hms.payload.dto.DoctorPatientChartUpdateRequestDTO;
import com.example.hms.payload.dto.PatientChartUpdateResponseDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientChartUpdateRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class PatientChartUpdateServiceImpl implements PatientChartUpdateService {
    private com.example.hms.service.notification.ClinicalWorkNotices workNotices;

    @org.springframework.beans.factory.annotation.Autowired
    public void setWorkNotices(com.example.hms.service.notification.ClinicalWorkNotices notices) {
        this.workNotices = notices;
    }

    /** Request properties a refusal names (QA D1352 class, round 30). */
    private static final String FIELD_HOSPITAL_ID = "hospitalId";


    private final PatientRepository patientRepository;
    private final HospitalRepository hospitalRepository;
    private final PatientHospitalRegistrationRepository registrationRepository;
    private final PatientChartUpdateRepository patientChartUpdateRepository;
    private final StaffRepository staffRepository;
    private final PatientChartUpdateMapper patientChartUpdateMapper;
    private final ObjectMapper objectMapper;
    private final RecordAccessPolicy recordAccessPolicy;
    private final CrossHospitalReachRecorder reachRecorder;

    @Override
    @Transactional(readOnly = true)
    public Page<PatientChartUpdateResponseDTO> listPatientChartUpdates(UUID patientId, UUID hospitalId, Pageable pageable) {
        validatePatientHospitalContext(patientId, hospitalId);
        // E9 #59 — chart updates follow the patient across the readable
        // hospitals (untagged, so they travel); every foreign row surfaced on
        // this page is accounted.
        UUID requesterUserId = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
        Set<UUID> readable = recordAccessPolicy.readableHospitalIds(requesterUserId, patientId, hospitalId);
        Page<PatientChartUpdateResponseDTO> page = patientChartUpdateRepository
            .findByPatient_IdAndHospital_IdIn(patientId, readable, pageable)
            .map(patientChartUpdateMapper::toResponseDto);
        reachRecorder.recordReach(patientId, hospitalId, requesterUserId, null,
            CrossHospitalReachRecorder.reachOf(page.getContent().stream().map(PatientChartUpdateResponseDTO::getHospitalId).toList(), hospitalId),
            "Cross-hospital chart update read on the treatment relationship");
        return page;
    }

    @Override
    @Transactional(readOnly = true)
    public PatientChartUpdateResponseDTO getPatientChartUpdate(UUID patientId, UUID hospitalId, UUID updateId) {
        validatePatientHospitalContext(patientId, hospitalId);
        PatientChartUpdate update = patientChartUpdateRepository.findById(updateId)
            .filter(entity -> Objects.equals(entity.getPatient().getId(), patientId))
            .filter(entity -> Objects.equals(entity.getHospital().getId(), hospitalId))
            .orElseThrow(() -> new ResourceNotFoundException("chartUpdate.notFound", updateId));
        return patientChartUpdateMapper.toResponseDto(update);
    }

    @Override
    @Transactional
    public PatientChartUpdateResponseDTO createPatientChartUpdate(
        UUID patientId,
        UUID hospitalId,
        UUID requesterUserId,
        UserRoleHospitalAssignment assignment,
        DoctorPatientChartUpdateRequestDTO request
    ) {
        if (request == null) {
            throw new BusinessException("chartUpdate.payloadRequired");
        }
        UUID effectiveHospitalId = hospitalId != null ? hospitalId : request.getHospitalId();
        // QA D1355 class (round 30): the hospital and the reason are named in one
        // refusal; the reason used to be refused only after every lookup passed.
        String updateReason = trim(request.getUpdateReason());
        com.example.hms.exception.RequiredFields.check()
            .require(request.getHospitalId() != null || hospitalId != null, FIELD_HOSPITAL_ID, "chartUpdate.hospitalRequired")
            .requireValue(effectiveHospitalId, FIELD_HOSPITAL_ID, "chartUpdate.hospitalUnresolved")
            .requireValue(updateReason, "updateReason", "chartUpdate.reasonRequired")
            .orThrow();
        validatePatientHospitalContext(patientId, effectiveHospitalId);

        if (assignment == null || assignment.getHospital() == null
            || !Objects.equals(assignment.getHospital().getId(), effectiveHospitalId)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "chartUpdate.assignmentMismatch");
        }

        Patient patient = patientRepository.findById(patientId)
            .orElseThrow(() -> new ResourceNotFoundException("patient.notFound", patientId));
        Hospital hospital = hospitalRepository.findClinicalById(effectiveHospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", effectiveHospitalId));

        Staff staff = staffRepository.findByUserIdAndHospitalId(requesterUserId, effectiveHospitalId)
            .orElseThrow(() -> new BusinessException("chartUpdate.staffNotFound"));


        int nextVersion = patientChartUpdateRepository
            .findTopByPatient_IdAndHospital_IdOrderByVersionNumberDesc(patientId, effectiveHospitalId)
            .map(PatientChartUpdate::getVersionNumber)
            .map(v -> v + 1)
            .orElse(1);

        PatientChartUpdate update = PatientChartUpdate.builder()
            .patient(patient)
            .hospital(hospital)
            .recordedBy(staff)
            .assignment(assignment)
            .versionNumber(nextVersion)
            .updateReason(updateReason)
            .summary(trim(request.getSummary()))
            .includeSensitive(Boolean.TRUE.equals(request.getIncludeSensitiveData()))
            .notifyCareTeam(Boolean.TRUE.equals(request.getNotifyCareTeam()))
            .sections(mapSections(request.getSections()))
            .attachments(mapAttachments(request.getAttachments()))
            .build();

        PatientChartUpdate saved = patientChartUpdateRepository.save(update);
        if (saved.isNotifyCareTeam() && workNotices != null) {
            saved.setNotifyCareTeam(workNotices.chartUpdated(patientId, effectiveHospitalId, staff, saved.getId()));
        }
        log.info("Saved chart update version {} for patient {} in hospital {}", nextVersion, patientId, effectiveHospitalId);
        return patientChartUpdateMapper.toResponseDto(saved);
    }

    private void validatePatientHospitalContext(UUID patientId, UUID hospitalId) {
        if (patientId == null) {
            throw new BusinessException("chartUpdate.patientRequired");
        }
        if (hospitalId == null) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "chartUpdate.hospitalIdRequired");
        }
        if (!patientRepository.existsById(patientId)) {
            throw new ResourceNotFoundException("patient.notFound", patientId);
        }
        if (!registrationRepository.isPatientRegisteredInHospitalFixed(patientId, hospitalId)) {
            // QA D1870 (round 53): a patient not registered here is "not found", like GET /patients/{id};
            // a distinct answer told a caller holding the id that the patient exists at another hospital.
            throw new ResourceNotFoundException("patient.notFound", patientId);
        }
    }

    private List<PatientChartSectionEntry> mapSections(List<DoctorChartSectionDTO> sections) {
        if (sections == null || sections.isEmpty()) {
            return List.of();
        }
        return sections.stream()
            .filter(Objects::nonNull)
            .map(section -> PatientChartSectionEntry.builder()
                .sectionType(section.getSectionType())
                .code(trim(section.getCode()))
                .display(trim(section.getDisplay()))
                .narrative(trim(section.getNarrative()))
                .status(trim(section.getStatus()))
                .severity(trim(section.getSeverity()))
                .sourceSystem(trim(section.getSourceSystem()))
                .occurredOn(section.getOccurredOn())
                .linkedResourceId(section.getLinkedResourceId())
                .sensitive(section.getSensitive())
                .authorNotes(trim(section.getAuthorNotes()))
                .detailsJson(serializeDetails(section.getDetails()))
                .build())
            .toList();
    }

    private List<PatientChartAttachment> mapAttachments(List<DoctorChartAttachmentDTO> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return List.of();
        }
        return attachments.stream()
            .filter(Objects::nonNull)
            .map(attachment -> PatientChartAttachment.builder()
                .storageKey(trim(attachment.getStorageKey()))
                .fileName(trim(attachment.getFileName()))
                .contentType(trim(attachment.getContentType()))
                .sizeBytes(attachment.getSizeBytes())
                .sha256(trim(attachment.getSha256()))
                .label(trim(attachment.getLabel()))
                .category(trim(attachment.getCategory()))
                .build())
            .toList();
    }

    private String trim(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String serializeDetails(Map<String, Object> details) {
        if (details == null || details.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(details);
        } catch (JacksonException e) {
            log.warn("Failed to serialize chart section details", e);
            throw new BusinessException("chartUpdate.detailsUnreadable");
        }
    }
}
