package com.example.hms.service.impl;

import com.example.hms.service.support.EducationProgressRows;
import com.example.hms.enums.EducationCategory;
import com.example.hms.enums.EducationComprehensionStatus;
import com.example.hms.enums.EducationResourceType;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.EducationResourceMapper;
import com.example.hms.mapper.PatientEducationProgressMapper;
import com.example.hms.mapper.PatientEducationQuestionMapper;
import com.example.hms.mapper.VisitEducationDocumentationMapper;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.model.education.EducationResource;
import com.example.hms.model.education.PatientEducationProgress;
import com.example.hms.model.education.PatientEducationQuestion;
import com.example.hms.model.education.VisitEducationDocumentation;
import com.example.hms.payload.dto.education.EducationResourceRequestDTO;
import com.example.hms.payload.dto.education.EducationResourceResponseDTO;
import com.example.hms.payload.dto.education.PatientEducationProgressRequestDTO;
import com.example.hms.payload.dto.education.PatientEducationProgressResponseDTO;
import com.example.hms.payload.dto.education.PatientEducationQuestionRequestDTO;
import com.example.hms.payload.dto.education.PatientEducationQuestionResponseDTO;
import com.example.hms.payload.dto.education.VisitEducationDocumentationRequestDTO;
import com.example.hms.payload.dto.education.VisitEducationDocumentationResponseDTO;
import com.example.hms.repository.EducationResourceRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientEducationProgressRepository;
import com.example.hms.repository.PatientEducationQuestionRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.VisitEducationDocumentationRepository;
import com.example.hms.service.EducationProgressWrites;
import com.example.hms.service.PatientEducationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
@Transactional
public class PatientEducationServiceImpl implements PatientEducationService {
    private static final String EDUCATION_DOCUMENTATION_NOT_FOUND_KEY = "education.documentation.notFound";
    private static final String EDUCATION_PROGRESS_NOT_FOUND_KEY = "education.progress.notFound";
    private static final String HOSPITAL_NOT_FOUND_KEY = "hospital.notFound";
    private static final String EDUCATION_RESOURCE_NOT_FOUND_KEY = "education.resource.notFound";
    private static final String PATIENT_NOT_FOUND_KEY = "patient.notFound";
    private static final String EDUCATION_QUESTION_NOT_FOUND_KEY = "education.question.notFound";


    private final EducationResourceRepository resourceRepository;
    private final PatientEducationProgressRepository progressRepository;
    private final VisitEducationDocumentationRepository documentationRepository;
    private final PatientEducationQuestionRepository questionRepository;
    private final PatientRepository patientRepository;
    private final com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;
    private final StaffRepository staffRepository;
    private final HospitalRepository hospitalRepository;
    private final EncounterRepository encounterRepository;
    private final EducationProgressWrites progressWrites;
    /**
     * The hospital check of the patient reads. A progress row, a visit note and a question are the working
     * record of the hospital that wrote them: read there, and by a verified super-admin in global view.
     */
    private final com.example.hms.service.support.RecordReadScope recordReadScope;

    private final EducationResourceMapper resourceMapper;
    private final PatientEducationProgressMapper progressMapper;
    private final VisitEducationDocumentationMapper documentationMapper;
    private final PatientEducationQuestionMapper questionMapper;

    // ==================== Education Resource Management ====================

    @Override
    public EducationResourceResponseDTO createResource(EducationResourceRequestDTO requestDTO, UUID hospitalId) {
        log.info("Creating education resource for hospital: {}", hospitalId);

        Hospital hospital = hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, hospitalId));

        // The mapper returns null for a null DTO; fail loudly instead of an NPE below.
        EducationResource resource = Objects.requireNonNull(resourceMapper.toEntity(requestDTO),
            "education resource request is required");
        resource.setHospitalId(hospital.getId());
        if (resource.getOrganizationId() == null && hospital.getOrganization() != null) {
            resource.setOrganizationId(hospital.getOrganization().getId());
        }
        if (resource.getCreatedBy() == null) {
            resource.setCreatedBy("system");
        }
        resource.setLastModifiedBy(resource.getLastModifiedBy() != null ? resource.getLastModifiedBy() : "system");
        resource.setUpdatedAt(LocalDateTime.now());

        EducationResource savedResource = resourceRepository.save(resource);
        log.info("Created education resource with id: {}", savedResource.getId());

        return resourceMapper.toResponseDTO(savedResource);
    }

    @Override
    public EducationResourceResponseDTO updateResource(UUID id, EducationResourceRequestDTO requestDTO) {
        log.info("Updating education resource: {}", id);

        EducationResource resource = resourceRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(EDUCATION_RESOURCE_NOT_FOUND_KEY, id));
        // QA r5 tenancy sweep: a write loads under the tenant guard.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(resource.getHospitalId(), EDUCATION_RESOURCE_NOT_FOUND_KEY, id);

        resourceMapper.updateEntityFromDTO(requestDTO, resource);
        resource.setUpdatedAt(LocalDateTime.now());

        EducationResource updatedResource = resourceRepository.save(resource);
        log.info("Updated education resource: {}", id);

        return resourceMapper.toResponseDTO(updatedResource);
    }

    @Override
    @Transactional(readOnly = true)
    public EducationResourceResponseDTO getResourceById(UUID id) {
        EducationResource resource = resourceRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(EDUCATION_RESOURCE_NOT_FOUND_KEY, id));
        return resourceMapper.toResponseDTO(resource);
    }

    @Override
    @Transactional(readOnly = true)
    public List<EducationResourceResponseDTO> getAllResources(UUID hospitalId) {
        // hospitalId == null -> super-admin global view: list across all hospitals.
        var resources = hospitalId != null
            ? resourceRepository.findByHospitalIdAndIsActiveTrueOrderByCreatedAtDesc(hospitalId)
            : resourceRepository.findByIsActiveTrueOrderByCreatedAtDesc();
        return resources.stream()
            .map(resourceMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<EducationResourceResponseDTO> searchResources(String searchTerm, UUID hospitalId) {
        return resourceRepository.searchResources(searchTerm, hospitalId).stream()
            .map(resourceMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<EducationResourceResponseDTO> getResourcesByCategory(EducationCategory category, UUID hospitalId) {
        var resources = hospitalId != null
            ? resourceRepository.findByCategoryAndHospitalIdAndIsActiveTrueOrderByCreatedAtDesc(category, hospitalId)
            : resourceRepository.findByCategoryAndIsActiveTrueOrderByCreatedAtDesc(category);
        return resources.stream()
            .map(resourceMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<EducationResourceResponseDTO> getResourcesByType(EducationResourceType type, UUID hospitalId) {
        var resources = hospitalId != null
            ? resourceRepository.findByResourceTypeAndHospitalIdAndIsActiveTrueOrderByCreatedAtDesc(type, hospitalId)
            : resourceRepository.findByResourceTypeAndIsActiveTrueOrderByCreatedAtDesc(type);
        return resources.stream()
            .map(resourceMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<EducationResourceResponseDTO> getResourcesByLanguage(String languageCode, UUID hospitalId) {
        var resources = hospitalId != null
            ? resourceRepository.findByPrimaryLanguageAndHospitalIdAndIsActiveTrueOrderByCreatedAtDesc(languageCode, hospitalId)
            : resourceRepository.findByPrimaryLanguageAndIsActiveTrueOrderByCreatedAtDesc(languageCode);
        return resources.stream()
            .map(resourceMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<EducationResourceResponseDTO> getPopularResourcesByCategory(EducationCategory category, UUID hospitalId) {
        return resourceRepository.findPopularResourcesByCategory(category, hospitalId).stream()
            .map(resourceMapper::toResponseDTO)
            .toList();
    }

    @Override
    public void deleteResource(UUID id) {
        log.info("Deleting education resource: {}", id);

        EducationResource resource = resourceRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(EDUCATION_RESOURCE_NOT_FOUND_KEY, id));
        // QA r5 tenancy sweep: a write loads under the tenant guard.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(resource.getHospitalId(), EDUCATION_RESOURCE_NOT_FOUND_KEY, id);

        resource.setIsActive(false);
        resource.setUpdatedAt(LocalDateTime.now());
        resourceRepository.save(resource);

        log.info("Soft deleted education resource: {}", id);
    }

    @Override
    public void incrementResourceViewCount(UUID resourceId) {
        EducationResource resource = resourceRepository.findById(resourceId)
            .orElseThrow(() -> new ResourceNotFoundException(EDUCATION_RESOURCE_NOT_FOUND_KEY, resourceId));

        resource.setViewCount(resource.getViewCount() + 1);
        resource.setUpdatedAt(LocalDateTime.now());
        resourceRepository.save(resource);
    }

    // ==================== Patient Progress Management ====================

    @Override
    public PatientEducationProgressResponseDTO trackProgress(
            UUID patientId, PatientEducationProgressRequestDTO requestDTO, UUID hospitalId) {
        log.info("Tracking progress for patient: {} on resource: {}", patientId, requestDTO.getResourceId());

        patientRepository.findById(patientId)
            .orElseThrow(() -> new ResourceNotFoundException(PATIENT_NOT_FOUND_KEY, patientId));

        EducationResource resource = resourceRepository.findById(requestDTO.getResourceId())
            .orElseThrow(() -> new ResourceNotFoundException(EDUCATION_RESOURCE_NOT_FOUND_KEY, requestDTO.getResourceId()));

        Hospital hospital = hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, hospitalId));
        // findById admits a patient registered at ANY of the caller's hospitals (QA D401):
        // the progress row is written at this hospital, so the patient must be registered here.
        patientRegistrationGuard.requireRegisteredAt(patientId, hospital.getId());

        PatientEducationProgress progress = progressRowFor(patientId, resource.getId(), hospital.getId(),
            requestDTO.getComprehensionStatus() != null
                ? requestDTO.getComprehensionStatus()
                : EducationComprehensionStatus.NOT_STARTED);

        progress.setPatientId(patientId);
        progress.setResourceId(resource.getId());
        progress.setHospitalId(hospital.getId());
        progressMapper.updateEntityFromDTO(requestDTO, progress);
        progress.setLastAccessedAt(LocalDateTime.now());
        progress.setAccessCount(progress.getAccessCount() + 1);
        progress.setUpdatedAt(LocalDateTime.now());

        // Set completion time if 100% complete
        if (requestDTO.getProgressPercentage() != null && requestDTO.getProgressPercentage() >= 100
                && progress.getCompletedAt() == null) {
            progress.setCompletedAt(LocalDateTime.now());
            progress.setComprehensionStatus(EducationComprehensionStatus.COMPLETED);
        }

        PatientEducationProgress savedProgress = progressRepository.save(progress);

        // Update resource average rating if rating provided
        if (requestDTO.getRating() != null) {
            updateResourceAverageRating(resource.getId());
        }

        log.info("Tracked progress with id: {}", savedProgress.getId());
        return progressMapper.toResponseDTO(savedProgress);
    }

    /**
     * The (patient, resource) progress row, created when there is none, in
     * this request's transaction (it exists only if the request commits).
     * Since V176 there is at most one
     * ({@code uk_patient_education_progress_patient_resource}): when two first
     * requests race, the loser's insert is a no-op (EducationProgressWrites)
     * and this request updates the winner's row instead of answering 500.
     */
    private PatientEducationProgress progressRowFor(UUID patientId, UUID resourceId, UUID hospitalId,
                                                    EducationComprehensionStatus initialStatus) {
        List<PatientEducationProgress> rows = progressRepository.findByPatientIdAndResourceId(patientId, resourceId);
        if (rows.isEmpty()) {
            if (!progressWrites.insertIfAbsent(patientId, resourceId, hospitalId, initialStatus)) {
                log.debug("education progress row for resource {} was created by a concurrent request", resourceId);
            }
            rows = progressRepository.findByPatientIdAndResourceId(patientId, resourceId);
        }
        return EducationProgressRows.canonical(rows)
            .orElseThrow(() -> new IllegalStateException("education progress row missing after insert"));
    }

    @Override
    public PatientEducationProgressResponseDTO updateProgress(UUID progressId, PatientEducationProgressRequestDTO requestDTO) {
        log.info("Updating progress: {}", progressId);

        PatientEducationProgress progress = progressRepository.findById(progressId)
            .orElseThrow(() -> new ResourceNotFoundException(EDUCATION_PROGRESS_NOT_FOUND_KEY, progressId));
        // QA r5 tenancy sweep: a write loads under the tenant guard.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(progress.getHospitalId(), EDUCATION_PROGRESS_NOT_FOUND_KEY, progressId);

        progressMapper.updateEntityFromDTO(requestDTO, progress);
        progress.setLastAccessedAt(LocalDateTime.now());
        progress.setUpdatedAt(LocalDateTime.now());

        // Set completion time if 100% complete
        if (requestDTO.getProgressPercentage() != null && requestDTO.getProgressPercentage() >= 100
                && progress.getCompletedAt() == null) {
            progress.setCompletedAt(LocalDateTime.now());
            progress.setComprehensionStatus(EducationComprehensionStatus.COMPLETED);
        }

        PatientEducationProgress updatedProgress = progressRepository.save(progress);

        // Update resource average rating if rating changed
        if (requestDTO.getRating() != null) {
            updateResourceAverageRating(progress.getResourceId());
        }

        return progressMapper.toResponseDTO(updatedProgress);
    }

    @Override
    @Transactional(readOnly = true)
    public PatientEducationProgressResponseDTO getProgressById(UUID progressId) {
        PatientEducationProgress progress = progressRepository.findById(progressId)
            .orElseThrow(() -> new ResourceNotFoundException(EDUCATION_PROGRESS_NOT_FOUND_KEY, progressId));
        if (!recordReadScope.admitsOwn(progress.getHospitalId())) {
            throw new ResourceNotFoundException(EDUCATION_PROGRESS_NOT_FOUND_KEY, progressId);
        }
        return progressMapper.toResponseDTO(progress);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientEducationProgressResponseDTO> getPatientProgress(UUID patientId) {
        UUID actingHospitalId = recordReadScope.requirePatient(patientId);
        return progressRepository.findByPatientIdOrderByLastAccessedAtDesc(patientId).stream()
            .filter(row -> recordedAt(actingHospitalId, row.getHospitalId()))
            .map(progressMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientEducationProgressResponseDTO> getInProgressResources(UUID patientId) {
        UUID actingHospitalId = recordReadScope.requirePatient(patientId);
        return progressRepository.findInProgressResources(patientId).stream()
            .filter(row -> recordedAt(actingHospitalId, row.getHospitalId()))
            .map(progressMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientEducationProgressResponseDTO> getCompletedResources(UUID patientId) {
        UUID actingHospitalId = recordReadScope.requirePatient(patientId);
        return progressRepository.findCompletedResources(patientId).stream()
            .filter(row -> recordedAt(actingHospitalId, row.getHospitalId()))
            .map(progressMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Long countCompletedResources(UUID patientId) {
        UUID actingHospitalId = recordReadScope.requirePatient(patientId);
        if (actingHospitalId == null) {
            return progressRepository.countCompletedResources(patientId);
        }
        return progressRepository.findCompletedResources(patientId).stream()
            .filter(row -> recordedAt(actingHospitalId, row.getHospitalId()))
            .count();
    }

    /** A row of the acting hospital; every row for a verified super-admin in global view ({@code null}). */
    private static boolean recordedAt(UUID actingHospitalId, UUID rowHospitalId) {
        return actingHospitalId == null || actingHospitalId.equals(rowHospitalId);
    }

    @Override
    @Transactional(readOnly = true)
    public Double calculateAverageRating(UUID resourceId) {
        return progressRepository.calculateAverageRating(resourceId);
    }

    private void updateResourceAverageRating(UUID resourceId) {
        Double avgRating = progressRepository.calculateAverageRating(resourceId);
        if (avgRating != null) {
            EducationResource resource = resourceRepository.findById(resourceId)
                .orElseThrow(() -> new ResourceNotFoundException(EDUCATION_RESOURCE_NOT_FOUND_KEY, resourceId));
            resource.setAverageRating(avgRating);
            resource.setUpdatedAt(LocalDateTime.now());
            resourceRepository.save(resource);
        }
    }

    private UUID educationStaffId(UUID userId, UUID hospitalId) {
        return staffRepository.findByUserIdAndHospitalId(userId, hospitalId)
            .filter(person -> com.example.hms.service.support.ActivePractitionerGuard.stillAt(person, hospitalId))
            .orElseThrow(() -> new ResourceNotFoundException("staff.notFound", userId)).getId();
    }

    // ==================== Visit Education Documentation ====================

    @Override
    public VisitEducationDocumentationResponseDTO documentVisitEducation(
            UUID userId, VisitEducationDocumentationRequestDTO requestDTO, UUID hospitalId) {
        log.info("Documenting visit education for encounter: {}", requestDTO.getEncounterId());

        UUID staffId = educationStaffId(userId, hospitalId);

        patientRepository.findById(requestDTO.getPatientId())
            .orElseThrow(() -> new ResourceNotFoundException(PATIENT_NOT_FOUND_KEY, requestDTO.getPatientId()));

        Encounter encounter = encounterRepository.findById(requestDTO.getEncounterId())
            .orElseThrow(() -> new ResourceNotFoundException("encounter.notfound", requestDTO.getEncounterId()));
        // QA r5 tenancy sweep: the documented encounter is one of this hospital's.
        if (encounter.getHospital() == null || !hospitalId.equals(encounter.getHospital().getId())
                || encounter.getPatient() == null || !requestDTO.getPatientId().equals(encounter.getPatient().getId())) {
            throw new ResourceNotFoundException("encounter.notfound", requestDTO.getEncounterId());
        }

        hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, hospitalId));
        // QA D401: the patient must be registered at the hospital the row is written in.
        patientRegistrationGuard.requireRegisteredAt(requestDTO.getPatientId(), hospitalId);

        VisitEducationDocumentation documentation = Objects.requireNonNull(
            documentationMapper.toEntity(requestDTO), "visit education request is required");
        documentation.setStaffId(staffId);
        documentation.setPatientId(requestDTO.getPatientId());
        documentation.setEncounterId(requestDTO.getEncounterId());
        documentation.setHospitalId(hospitalId);

        VisitEducationDocumentation savedDocumentation = documentationRepository.save(documentation);
        log.info("Documented visit education with id: {}", savedDocumentation.getId());

        return documentationMapper.toResponseDTO(savedDocumentation);
    }

    @Override
    public VisitEducationDocumentationResponseDTO updateVisitDocumentation(
            UUID documentationId, VisitEducationDocumentationRequestDTO requestDTO) {
        log.info("Updating visit education documentation: {}", documentationId);

        VisitEducationDocumentation documentation = documentationRepository.findById(documentationId)
            .orElseThrow(() -> new ResourceNotFoundException(EDUCATION_DOCUMENTATION_NOT_FOUND_KEY, documentationId));
        // QA r5 tenancy sweep: a write loads under the tenant guard.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(documentation.getHospitalId(), EDUCATION_DOCUMENTATION_NOT_FOUND_KEY, documentationId);

        documentationMapper.updateEntityFromDTO(requestDTO, documentation);

        VisitEducationDocumentation updatedDocumentation = documentationRepository.save(documentation);
        return documentationMapper.toResponseDTO(updatedDocumentation);
    }

    @Override
    @Transactional(readOnly = true)
    public VisitEducationDocumentationResponseDTO getVisitDocumentationById(UUID documentationId) {
        VisitEducationDocumentation documentation = documentationRepository.findById(documentationId)
            .orElseThrow(() -> new ResourceNotFoundException(EDUCATION_DOCUMENTATION_NOT_FOUND_KEY, documentationId));
        if (!recordReadScope.admitsOwn(documentation.getHospitalId())) {
            throw new ResourceNotFoundException(EDUCATION_DOCUMENTATION_NOT_FOUND_KEY, documentationId);
        }
        return documentationMapper.toResponseDTO(documentation);
    }

    @Override
    @Transactional(readOnly = true)
    public List<VisitEducationDocumentationResponseDTO> getPatientVisitDocumentation(UUID patientId) {
        UUID actingHospitalId = recordReadScope.requirePatient(patientId);
        return documentationRepository.findByPatientIdOrderByCreatedAtDesc(patientId).stream()
            .filter(row -> recordedAt(actingHospitalId, row.getHospitalId()))
            .map(documentationMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<VisitEducationDocumentationResponseDTO> getRecentProviderDocumentation(UUID userId, UUID hospitalId, int daysBack) {
        UUID staffId = educationStaffId(userId, hospitalId);
        LocalDateTime since = LocalDateTime.now().minusDays(daysBack);
        // The caller's own notes, at the hospital they are acting at: not the ones they wrote elsewhere.
        UUID actingHospitalId = com.example.hms.security.tenant.TenantOwnership.actingHospitalIdOrNullForGlobal();
        return documentationRepository.findRecentByProvider(staffId, since).stream()
            .filter(row -> hospitalId.equals(row.getHospitalId()))
            .filter(row -> recordedAt(actingHospitalId, row.getHospitalId()))
            .map(documentationMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasDiscussedCategory(UUID patientId, EducationCategory category) {
        UUID actingHospitalId = recordReadScope.requirePatient(patientId);
        if (actingHospitalId == null) {
            return documentationRepository.hasDiscussedCategory(patientId, category);
        }
        return documentationRepository.findByPatientIdAndCategoryOrderByCreatedAtDesc(patientId, category).stream()
            .anyMatch(row -> recordedAt(actingHospitalId, row.getHospitalId()));
    }

    // ==================== Patient Questions ====================

    @Override
    public PatientEducationQuestionResponseDTO submitQuestion(
            UUID patientId, PatientEducationQuestionRequestDTO requestDTO, UUID hospitalId) {
        log.info("Submitting question from patient: {}", patientId);

        patientRepository.findById(patientId)
            .orElseThrow(() -> new ResourceNotFoundException(PATIENT_NOT_FOUND_KEY, patientId));

        hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, hospitalId));
        patientRegistrationGuard.requireRegisteredAt(patientId, hospitalId);

        PatientEducationQuestion question = questionMapper.toEntity(requestDTO);
        if (question == null) {
            // MapStruct maps null source -> null result; a null body here means
            // the request never reached validation, so fail diagnosably rather
            // than NPE on the next line.
            throw new IllegalStateException("No question payload was supplied.");
        }
        question.setPatientId(patientId);
        question.setHospitalId(hospitalId);

        if (requestDTO.getResourceId() != null) {
            EducationResource resource = resourceRepository.findById(requestDTO.getResourceId())
                .orElseThrow(() -> new ResourceNotFoundException(EDUCATION_RESOURCE_NOT_FOUND_KEY, requestDTO.getResourceId()));
            question.setResourceId(resource.getId());
        }

        question.setIsAnswered(Boolean.FALSE);
        question.setAppointmentScheduled(Boolean.FALSE);

        PatientEducationQuestion savedQuestion = questionRepository.save(question);
        log.info("Submitted question with id: {}", savedQuestion.getId());

        return questionMapper.toResponseDTO(savedQuestion);
    }

    @Override
    public PatientEducationQuestionResponseDTO answerQuestion(UUID questionId, String answerText, UUID staffId) {
        log.info("Answering question: {} by staff: {}", questionId, staffId);

        PatientEducationQuestion question = questionRepository.findById(questionId)
            .orElseThrow(() -> new ResourceNotFoundException(EDUCATION_QUESTION_NOT_FOUND_KEY, questionId));
        // QA r5 tenancy sweep: a write loads under the tenant guard.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(question.getHospitalId(), EDUCATION_QUESTION_NOT_FOUND_KEY, questionId);

        staffRepository.findById(staffId)
            .orElseThrow(() -> new ResourceNotFoundException("staff.notFound", staffId));

        question.setAnswer(answerText);
        question.setAnsweredByStaffId(staffId);
        question.setAnsweredAt(LocalDateTime.now());
        question.setIsAnswered(true);
        question.setUpdatedAt(LocalDateTime.now());

        PatientEducationQuestion updatedQuestion = questionRepository.save(question);
        log.info("Answered question: {}", questionId);

        return questionMapper.toResponseDTO(updatedQuestion);
    }

    @Override
    public PatientEducationQuestionResponseDTO updateQuestion(UUID questionId, PatientEducationQuestionRequestDTO requestDTO) {
        log.info("Updating question: {}", questionId);

        PatientEducationQuestion question = questionRepository.findById(questionId)
            .orElseThrow(() -> new ResourceNotFoundException(EDUCATION_QUESTION_NOT_FOUND_KEY, questionId));
        // QA r5 tenancy sweep: a write loads under the tenant guard.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(question.getHospitalId(), EDUCATION_QUESTION_NOT_FOUND_KEY, questionId);

        questionMapper.updateEntityFromDTO(requestDTO, question);
        question.setUpdatedAt(LocalDateTime.now());

        PatientEducationQuestion updatedQuestion = questionRepository.save(question);
        return questionMapper.toResponseDTO(updatedQuestion);
    }

    @Override
    @Transactional(readOnly = true)
    public PatientEducationQuestionResponseDTO getQuestionById(UUID questionId) {
        PatientEducationQuestion question = questionRepository.findById(questionId)
            .orElseThrow(() -> new ResourceNotFoundException(EDUCATION_QUESTION_NOT_FOUND_KEY, questionId));
        if (!recordReadScope.admitsOwn(question.getHospitalId())) {
            throw new ResourceNotFoundException(EDUCATION_QUESTION_NOT_FOUND_KEY, questionId);
        }
        return questionMapper.toResponseDTO(question);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientEducationQuestionResponseDTO> getPatientQuestions(UUID patientId) {
        UUID actingHospitalId = recordReadScope.requirePatient(patientId);
        return questionRepository.findByPatientIdOrderByCreatedAtDesc(patientId).stream()
            .filter(row -> recordedAt(actingHospitalId, row.getHospitalId()))
            .map(questionMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientEducationQuestionResponseDTO> getUnansweredQuestions(UUID hospitalId) {
        var questions = hospitalId != null
            ? questionRepository.findByIsAnsweredFalseAndHospitalIdOrderByIsUrgentDescCreatedAtDesc(hospitalId)
            : questionRepository.findByIsAnsweredFalseOrderByIsUrgentDescCreatedAtDesc();
        return questions.stream()
            .map(questionMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientEducationQuestionResponseDTO> getUrgentQuestions(UUID hospitalId) {
        var questions = hospitalId != null
            ? questionRepository.findByHospitalIdAndIsUrgentTrueAndIsAnsweredFalseOrderByCreatedAtAsc(hospitalId)
            : questionRepository.findByIsUrgentTrueAndIsAnsweredFalseOrderByCreatedAtAsc();
        return questions.stream()
            .map(questionMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientEducationQuestionResponseDTO> getQuestionsRequiringAppointment(UUID hospitalId) {
        return questionRepository.findUnansweredRequiringAppointment(hospitalId).stream()
            .map(questionMapper::toResponseDTO)
            .toList();
    }
}
