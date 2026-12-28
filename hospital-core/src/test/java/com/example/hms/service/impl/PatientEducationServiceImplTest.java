package com.example.hms.service.impl;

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
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientEducationProgressRepository;
import com.example.hms.repository.PatientEducationQuestionRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.VisitEducationDocumentationRepository;
import com.example.hms.service.EducationProgressWrites;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings({"java:S100", "java:S1450", "java:S1192"})
class PatientEducationServiceImplTest {

    @Mock
    private com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;

    @Mock
    private EducationResourceRepository resourceRepository;
    @Mock
    private PatientEducationProgressRepository progressRepository;
    @Mock
    private VisitEducationDocumentationRepository documentationRepository;
    @Mock
    private PatientEducationQuestionRepository questionRepository;
    @Mock
    private PatientRepository patientRepository;
    @Mock
    private StaffRepository staffRepository;
    @Mock
    private HospitalRepository hospitalRepository;
    @Mock
    private EncounterRepository encounterRepository;
    @Mock
    private EducationProgressWrites progressWrites;
    @Mock
    private com.example.hms.service.support.RecordReadScope recordReadScope;

    private EducationResourceMapper resourceMapper;
    private PatientEducationProgressMapper progressMapper;
    private VisitEducationDocumentationMapper documentationMapper;
    private PatientEducationQuestionMapper questionMapper;

    private PatientEducationServiceImpl service;

    private UUID hospitalId;
    private UUID patientId;
    private UUID staffId;
    private UUID resourceId;
    private Hospital hospital;
    private Patient patient;
    private Staff staff;
    private EducationResource resource;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        
        resourceMapper = new EducationResourceMapper();
        progressMapper = new PatientEducationProgressMapper();
        documentationMapper = new VisitEducationDocumentationMapper();
        questionMapper = new PatientEducationQuestionMapper();
        
        service = new PatientEducationServiceImpl(
            resourceRepository,
            progressRepository,
            documentationRepository,
            questionRepository,
            patientRepository,
            patientRegistrationGuard,
            staffRepository,
            hospitalRepository,
            encounterRepository,
            progressWrites,
            recordReadScope,
            resourceMapper,
            progressMapper,
            documentationMapper,
            questionMapper
        );

        hospitalId = UUID.randomUUID();
        // The caller acts at the hospital of the rows these tests build, unless a test says otherwise.
        when(recordReadScope.admitsOwn(any())).thenAnswer(call -> hospitalId.equals(call.getArgument(0)));
        patientId = UUID.randomUUID();
        staffId = UUID.randomUUID();
        resourceId = UUID.randomUUID();

        hospital = new Hospital();
        hospital.setId(hospitalId);
        hospital.setName("Test Hospital");
        hospital.setCode("TEST-01");
        hospital.setActive(true);

        patient = new Patient();
        patient.setId(patientId);
        patient.setFirstName("Jane");
        patient.setLastName("Doe");

        staff = new Staff();
        staff.setId(staffId);

        resource = EducationResource.builder()
            .hospitalId(hospitalId)
            .title("Prenatal Care 101")
            .description("Basic prenatal care information")
            .textContent("Content here")
            .resourceType(EducationResourceType.ARTICLE)
            .category(EducationCategory.PRENATAL_CARE)
            .primaryLanguage("en")
            .isActive(true)
            .isEvidenceBased(true)
            .createdBy("tester")
            .lastModifiedBy("tester")
            .build();
        resource.setId(resourceId);
    }

    // ==================== Resource Management Tests ====================

    @Test
    void createResource_shouldCreateNewResource() {
        // Given
        EducationResourceRequestDTO requestDTO = EducationResourceRequestDTO.builder()
            .title("New Resource")
            .description("Description")
            .textContent("Content")
            .resourceType(EducationResourceType.VIDEO)
            .category(EducationCategory.NUTRITION)
            .build();

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(resourceRepository.save(any(EducationResource.class))).thenAnswer(invocation -> {
            EducationResource saved = invocation.getArgument(0);
            saved.setId(UUID.randomUUID());
            return saved;
        });

        // When
        EducationResourceResponseDTO result = service.createResource(requestDTO, hospitalId);

        // Then
        assertThat(result).isNotNull();
        assertThat(result.getTitle()).isEqualTo("New Resource");
        assertThat(result.getResourceType()).isEqualTo(EducationResourceType.VIDEO);
        verify(resourceRepository).save(any(EducationResource.class));
    }

    @Test
    void createResource_shouldThrowExceptionWhenHospitalNotFound() {
        // Given
        EducationResourceRequestDTO requestDTO = EducationResourceRequestDTO.builder()
            .title("New Resource")
            .build();

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.empty());

        // When & Then
        assertThatThrownBy(() -> service.createResource(requestDTO, hospitalId))
            .isInstanceOf(ResourceNotFoundException.class)
            .extracting(e -> ((ResourceNotFoundException) e).getMessageKey())
            .isEqualTo("hospital.notFound");
    }

    @Test
    void updateResource_shouldUpdateExistingResource() {
        // Given
        EducationResourceRequestDTO requestDTO = EducationResourceRequestDTO.builder()
            .title("Updated Title")
            .description("Updated Description")
            .build();

        when(resourceRepository.findById(resourceId)).thenReturn(Optional.of(resource));
        when(resourceRepository.save(any(EducationResource.class))).thenAnswer(i -> i.getArgument(0));

        // When
        EducationResourceResponseDTO result = service.updateResource(resourceId, requestDTO);

        // Then
        assertThat(result).isNotNull();
        assertThat(result.getTitle()).isEqualTo("Updated Title");
        verify(resourceRepository).save(resource);
    }

    @Test
    void getAllResources_shouldReturnActiveResourcesForHospital() {
        // Given
        when(resourceRepository.findByHospitalIdAndIsActiveTrueOrderByCreatedAtDesc(hospitalId))
            .thenReturn(List.of(resource));

        // When
        List<EducationResourceResponseDTO> results = service.getAllResources(hospitalId);

        // Then
        assertThat(results).hasSize(1);
        assertThat(results.get(0).getTitle()).isEqualTo("Prenatal Care 101");
    }

    @Test
    void getResourceById_shouldReturnMappedDto() {
        // Given
        when(resourceRepository.findById(resourceId)).thenReturn(Optional.of(resource));

        // When
        EducationResourceResponseDTO result = service.getResourceById(resourceId);

        // Then
        assertThat(result.getId()).isEqualTo(resourceId);
        assertThat(result.getCategory()).isEqualTo(EducationCategory.PRENATAL_CARE);
    }

    @Test
    void getResourceFilters_shouldDelegateToRepositoryQueries() {
        // Given
        when(resourceRepository.findByCategoryAndHospitalIdAndIsActiveTrueOrderByCreatedAtDesc(
            EducationCategory.PRENATAL_CARE, hospitalId)).thenReturn(List.of(resource));
        when(resourceRepository.findByResourceTypeAndHospitalIdAndIsActiveTrueOrderByCreatedAtDesc(
            EducationResourceType.ARTICLE, hospitalId)).thenReturn(List.of(resource));
        when(resourceRepository.findByPrimaryLanguageAndHospitalIdAndIsActiveTrueOrderByCreatedAtDesc(
            "en", hospitalId)).thenReturn(List.of(resource));
        when(resourceRepository.findPopularResourcesByCategory(EducationCategory.PRENATAL_CARE, hospitalId))
            .thenReturn(List.of(resource));

        // When
        List<EducationResourceResponseDTO> byCategory = service.getResourcesByCategory(EducationCategory.PRENATAL_CARE, hospitalId);
        List<EducationResourceResponseDTO> byType = service.getResourcesByType(EducationResourceType.ARTICLE, hospitalId);
        List<EducationResourceResponseDTO> byLanguage = service.getResourcesByLanguage("en", hospitalId);
        List<EducationResourceResponseDTO> popular = service.getPopularResourcesByCategory(EducationCategory.PRENATAL_CARE, hospitalId);

        // Then
        assertThat(byCategory).hasSize(1);
        assertThat(byType).hasSize(1);
        assertThat(byLanguage).hasSize(1);
        assertThat(popular).hasSize(1);
    }

    @Test
    void searchResources_shouldFindMatchingResources() {
        // Given
        when(resourceRepository.searchResources("prenatal", hospitalId))
            .thenReturn(List.of(resource));

        // When
        List<EducationResourceResponseDTO> results = service.searchResources("prenatal", hospitalId);

        // Then
        assertThat(results).hasSize(1);
        assertThat(results.get(0).getTitle()).contains("Prenatal");
    }

    @Test
    void incrementResourceViewCount_shouldIncreaseViewCount() {
        // Given
        Long initialViewCount = resource.getViewCount();
        when(resourceRepository.findById(resourceId)).thenReturn(Optional.of(resource));
        when(resourceRepository.save(any(EducationResource.class))).thenAnswer(i -> i.getArgument(0));

        // When
        service.incrementResourceViewCount(resourceId);

        // Then
        ArgumentCaptor<EducationResource> captor = ArgumentCaptor.forClass(EducationResource.class);
        verify(resourceRepository).save(captor.capture());
        assertThat(captor.getValue().getViewCount()).isEqualTo(initialViewCount + 1);
    }

    @Test
    void deleteResource_shouldSoftDeleteResource() {
        // Given
        when(resourceRepository.findById(resourceId)).thenReturn(Optional.of(resource));
        when(resourceRepository.save(any(EducationResource.class))).thenAnswer(i -> i.getArgument(0));

        // When
        service.deleteResource(resourceId);

        // Then
        ArgumentCaptor<EducationResource> captor = ArgumentCaptor.forClass(EducationResource.class);
        verify(resourceRepository).save(captor.capture());
        EducationResource saved = captor.getValue();
        assertThat(saved.getIsActive()).isFalse();
        assertThat(saved.getUpdatedAt()).isNotNull();
    }

    @Test
    void deleteResource_shouldThrowWhenResourceMissing() {
        // Given
        when(resourceRepository.findById(resourceId)).thenReturn(Optional.empty());

        // When & Then
        assertThatThrownBy(() -> service.deleteResource(resourceId))
            .isInstanceOf(ResourceNotFoundException.class)
            .extracting(e -> ((ResourceNotFoundException) e).getMessageKey())
            .isEqualTo("education.resource.notFound");
    }

    // ==================== Progress Tracking Tests ====================

    @Test
    void trackProgress_patientNotRegisteredAtTheActingHospital_isNotFoundAndSavesNothing() {
        // findById is registration-scoped to ANY of the caller's hospitals (QA D401).
        PatientEducationProgressRequestDTO requestDTO = PatientEducationProgressRequestDTO.builder()
            .resourceId(resourceId).progressPercentage(50).build();
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(resourceRepository.findById(resourceId)).thenReturn(Optional.of(resource));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        doThrow(new ResourceNotFoundException("patient.notfound", patientId))
            .when(patientRegistrationGuard).requireRegisteredAt(patientId, hospitalId);

        assertThatThrownBy(() -> service.trackProgress(patientId, requestDTO, hospitalId))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(progressWrites, never()).insertIfAbsent(any(), any(), any(), any());
        verify(progressRepository, never()).save(any());
    }

    @Test
    void trackProgress_shouldCreateNewProgressWhenNotExists() {
        // Given
        PatientEducationProgressRequestDTO requestDTO = PatientEducationProgressRequestDTO.builder()
            .resourceId(resourceId)
            .comprehensionStatus(EducationComprehensionStatus.IN_PROGRESS)
            .progressPercentage(50)
            .build();

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(resourceRepository.findById(resourceId)).thenReturn(Optional.of(resource));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        // No row yet: the service inserts one in this request's transaction,
        // then reads back what the database now holds and updates it.
        PatientEducationProgress inserted = freshlyInsertedRow(EducationComprehensionStatus.IN_PROGRESS);
        when(progressRepository.findByPatientIdAndResourceId(patientId, resourceId))
            .thenReturn(java.util.List.of(), java.util.List.of(inserted));
        when(progressWrites.insertIfAbsent(patientId, resourceId, hospitalId, EducationComprehensionStatus.IN_PROGRESS))
            .thenReturn(true);
        when(progressRepository.save(any(PatientEducationProgress.class))).thenAnswer(i -> i.getArgument(0));

        // When
        PatientEducationProgressResponseDTO result = service.trackProgress(patientId, requestDTO, hospitalId);

        // Then
        assertThat(result).isNotNull();
        assertThat(result.getProgressPercentage()).isEqualTo(50);
        assertThat(result.getAccessCount()).isEqualTo(1);
        verify(progressWrites).insertIfAbsent(patientId, resourceId, hospitalId, EducationComprehensionStatus.IN_PROGRESS);
        verify(progressRepository).save(inserted);
    }

    @Test
    void trackProgress_whenAConcurrentRequestCreatedTheRowFirst_updatesThatRowInsteadOfFailing() {
        // Both requests saw no row. The other one's insert won the unique key
        // (uk_patient_education_progress_patient_resource, V176), so this
        // insert is a no-op; the service must update the winner's row, not
        // answer 500 and not create a second one.
        PatientEducationProgressRequestDTO requestDTO = PatientEducationProgressRequestDTO.builder()
            .resourceId(resourceId)
            .progressPercentage(40)
            .build();
        PatientEducationProgress winner = freshlyInsertedRow(EducationComprehensionStatus.NOT_STARTED);
        winner.setAccessCount(1);

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(resourceRepository.findById(resourceId)).thenReturn(Optional.of(resource));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(progressRepository.findByPatientIdAndResourceId(patientId, resourceId))
            .thenReturn(java.util.List.of(), java.util.List.of(winner));
        when(progressWrites.insertIfAbsent(patientId, resourceId, hospitalId, EducationComprehensionStatus.NOT_STARTED))
            .thenReturn(false);
        when(progressRepository.save(any(PatientEducationProgress.class))).thenAnswer(i -> i.getArgument(0));

        PatientEducationProgressResponseDTO result = service.trackProgress(patientId, requestDTO, hospitalId);

        assertThat(result.getId()).isEqualTo(winner.getId());
        assertThat(result.getProgressPercentage()).isEqualTo(40);
        assertThat(result.getAccessCount()).isEqualTo(2);
        verify(progressRepository).save(winner);
    }

    @Test
    void trackProgress_whenARowExists_neverInserts() {
        PatientEducationProgress existing = freshlyInsertedRow(EducationComprehensionStatus.IN_PROGRESS);
        PatientEducationProgressRequestDTO requestDTO = PatientEducationProgressRequestDTO.builder()
            .resourceId(resourceId)
            .progressPercentage(10)
            .build();

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(resourceRepository.findById(resourceId)).thenReturn(Optional.of(resource));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(progressRepository.findByPatientIdAndResourceId(patientId, resourceId))
            .thenReturn(java.util.List.of(existing));
        when(progressRepository.save(any(PatientEducationProgress.class))).thenAnswer(i -> i.getArgument(0));

        service.trackProgress(patientId, requestDTO, hospitalId);

        verify(progressWrites, never()).insertIfAbsent(any(), any(), any(), any());
        verify(progressRepository).save(existing);
    }

    @Test
    void trackProgress_whenTheInsertFailsForAnotherReason_propagatesIt() {
        // Only the (patient, resource) key losing a race is absorbed (inside
        // EducationProgressWrites); any other failure reaches the caller and
        // rolls the request back, nothing is saved.
        PatientEducationProgressRequestDTO requestDTO = PatientEducationProgressRequestDTO.builder()
            .resourceId(resourceId)
            .build();
        DataIntegrityViolationException refusal = new DataIntegrityViolationException("some other constraint");

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(resourceRepository.findById(resourceId)).thenReturn(Optional.of(resource));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(progressRepository.findByPatientIdAndResourceId(patientId, resourceId)).thenReturn(java.util.List.of());
        when(progressWrites.insertIfAbsent(patientId, resourceId, hospitalId, EducationComprehensionStatus.NOT_STARTED))
            .thenThrow(refusal);

        assertThatThrownBy(() -> service.trackProgress(patientId, requestDTO, hospitalId)).isSameAs(refusal);
        verify(progressRepository, never()).save(any(PatientEducationProgress.class));
    }

    /** The row EducationProgressWrites.insertIfAbsent leaves, as the re-read returns it. */
    private PatientEducationProgress freshlyInsertedRow(EducationComprehensionStatus status) {
        PatientEducationProgress row = PatientEducationProgress.builder()
            .patientId(patientId)
            .resourceId(resourceId)
            .hospitalId(hospitalId)
            .comprehensionStatus(status)
            .progressPercentage(0)
            .accessCount(0)
            .timeSpentSeconds(0L)
            .startedAt(LocalDateTime.now())
            .build();
        row.setId(UUID.randomUUID());
        return row;
    }

    @Test
    void trackProgress_shouldUpdateExistingProgress() {
        // Given
        PatientEducationProgress existingProgress = PatientEducationProgress.builder()
            .patientId(patientId)
            .resourceId(resourceId)
            .hospitalId(hospitalId)
            .comprehensionStatus(EducationComprehensionStatus.IN_PROGRESS)
            .accessCount(5)
            .progressPercentage(30)
            .build();
        existingProgress.setId(UUID.randomUUID());

        PatientEducationProgressRequestDTO requestDTO = PatientEducationProgressRequestDTO.builder()
            .resourceId(resourceId)
            .progressPercentage(60)
            .rating(4)
            .build();

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(resourceRepository.findById(resourceId)).thenReturn(Optional.of(resource));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(progressRepository.findByPatientIdAndResourceId(patientId, resourceId))
            .thenReturn(java.util.List.of(existingProgress));
        when(progressRepository.save(any(PatientEducationProgress.class))).thenAnswer(i -> i.getArgument(0));
        when(progressRepository.calculateAverageRating(resourceId)).thenReturn(4.0);
        when(resourceRepository.findById(resourceId)).thenReturn(Optional.of(resource));

        // When
        PatientEducationProgressResponseDTO result = service.trackProgress(patientId, requestDTO, hospitalId);

        // Then
        assertThat(result).isNotNull();
        assertThat(result.getProgressPercentage()).isEqualTo(60);
        assertThat(result.getAccessCount()).isEqualTo(6); // Incremented
    }

    @Test
    void trackProgress_shouldMarkCompletedWhenProgressIs100() {
        // Given
        PatientEducationProgressRequestDTO requestDTO = PatientEducationProgressRequestDTO.builder()
            .resourceId(resourceId)
            .progressPercentage(100)
            .build();

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(resourceRepository.findById(resourceId)).thenReturn(Optional.of(resource));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(progressRepository.findByPatientIdAndResourceId(patientId, resourceId))
            .thenReturn(java.util.List.of(), java.util.List.of(freshlyInsertedRow(EducationComprehensionStatus.NOT_STARTED)));
        when(progressRepository.save(any(PatientEducationProgress.class))).thenAnswer(i -> i.getArgument(0));

        // When
        PatientEducationProgressResponseDTO result = service.trackProgress(patientId, requestDTO, hospitalId);

        // Then
        ArgumentCaptor<PatientEducationProgress> captor = ArgumentCaptor.forClass(PatientEducationProgress.class);
        verify(progressRepository).save(captor.capture());
        assertThat(captor.getValue().getCompletedAt()).isNotNull();
        assertThat(captor.getValue().getComprehensionStatus()).isEqualTo(EducationComprehensionStatus.COMPLETED);
        assertThat(result.getComprehensionStatus()).isEqualTo(EducationComprehensionStatus.COMPLETED);
    }

    @Test
    void updateProgress_shouldCompleteAndRefreshAverageRating() {
        // Given
        UUID progressId = UUID.randomUUID();
        PatientEducationProgress progress = PatientEducationProgress.builder()
            .patientId(patientId)
            .resourceId(resourceId)
            .hospitalId(hospitalId)
            .progressPercentage(80)
            .comprehensionStatus(EducationComprehensionStatus.IN_PROGRESS)
            .accessCount(2)
            .build();
        progress.setId(progressId);

        PatientEducationProgressRequestDTO requestDTO = PatientEducationProgressRequestDTO.builder()
            .progressPercentage(100)
            .rating(5)
            .build();

        when(progressRepository.findById(progressId)).thenReturn(Optional.of(progress));
        when(progressRepository.save(any(PatientEducationProgress.class))).thenAnswer(i -> i.getArgument(0));
        when(progressRepository.calculateAverageRating(resourceId)).thenReturn(4.5);
        when(resourceRepository.findById(resourceId)).thenReturn(Optional.of(resource));
        when(resourceRepository.save(any(EducationResource.class))).thenAnswer(i -> i.getArgument(0));

        // When
        PatientEducationProgressResponseDTO result = service.updateProgress(progressId, requestDTO);

        // Then
    assertThat(result.getComprehensionStatus()).isEqualTo(EducationComprehensionStatus.COMPLETED);
    assertThat(result.getCompletedAt()).isNotNull();
        verify(resourceRepository).save(resource);
        assertThat(resource.getAverageRating()).isEqualTo(4.5);
    }

    @Test
    void updateProgress_shouldThrowWhenProgressMissing() {
        // Given
        UUID progressId = UUID.randomUUID();
        PatientEducationProgressRequestDTO requestDTO = PatientEducationProgressRequestDTO.builder()
            .progressPercentage(10)
            .build();

        when(progressRepository.findById(progressId)).thenReturn(Optional.empty());

        // When & Then
        assertThatThrownBy(() -> service.updateProgress(progressId, requestDTO))
            .isInstanceOf(ResourceNotFoundException.class)
            .extracting(e -> ((ResourceNotFoundException) e).getMessageKey())
            .isEqualTo("education.progress.notFound");
    }

    @Test
    void getPatientProgress_shouldReturnAllProgressForPatient() {
        // Given
        PatientEducationProgress progress = PatientEducationProgress.builder()
            .patientId(patientId)
            .resourceId(resourceId)
            .hospitalId(hospitalId)
            .progressPercentage(75)
            .build();
        progress.setId(UUID.randomUUID());

        when(progressRepository.findByPatientIdOrderByLastAccessedAtDesc(patientId)).thenReturn(List.of(progress));

        // When
        List<PatientEducationProgressResponseDTO> results = service.getPatientProgress(patientId);

        // Then
        assertThat(results).hasSize(1);
        assertThat(results.get(0).getProgressPercentage()).isEqualTo(75);
    }

    @Test
    void progressLookupsShouldReturnMappedDtosAndAggregates() {
        // Given
        PatientEducationProgress inProgress = PatientEducationProgress.builder()
            .patientId(patientId)
            .resourceId(resourceId)
            .progressPercentage(40)
            .comprehensionStatus(EducationComprehensionStatus.IN_PROGRESS)
            .build();
        inProgress.setId(UUID.randomUUID());

        PatientEducationProgress completed = PatientEducationProgress.builder()
            .patientId(patientId)
            .resourceId(resourceId)
            .progressPercentage(100)
            .comprehensionStatus(EducationComprehensionStatus.COMPLETED)
            .build();
        completed.setId(UUID.randomUUID());

        when(progressRepository.findInProgressResources(patientId)).thenReturn(List.of(inProgress));
        when(progressRepository.findCompletedResources(patientId)).thenReturn(List.of(completed));
        when(progressRepository.countCompletedResources(patientId)).thenReturn(3L);
        when(progressRepository.calculateAverageRating(resourceId)).thenReturn(4.2);

        // When
        List<PatientEducationProgressResponseDTO> inProgressResults = service.getInProgressResources(patientId);
        List<PatientEducationProgressResponseDTO> completedResults = service.getCompletedResources(patientId);
        Long completedCount = service.countCompletedResources(patientId);
        Double averageRating = service.calculateAverageRating(resourceId);

        // Then
        assertThat(inProgressResults).hasSize(1);
        assertThat(inProgressResults.get(0).getProgressPercentage()).isEqualTo(40);
        assertThat(completedResults).hasSize(1);
        assertThat(completedResults.get(0).getComprehensionStatus()).isEqualTo(EducationComprehensionStatus.COMPLETED);
        assertThat(completedCount).isEqualTo(3L);
        assertThat(averageRating).isEqualTo(4.2);
    }

    // ==================== Question Management Tests ====================

    @Test
    void submitQuestion_shouldCreateNewQuestion() {
        // Given
        PatientEducationQuestionRequestDTO requestDTO = PatientEducationQuestionRequestDTO.builder()
            .resourceId(resourceId)
            .questionText("What should I eat during pregnancy?")
            .isUrgent(false)
            .build();

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(resourceRepository.findById(resourceId)).thenReturn(Optional.of(resource));
        when(questionRepository.save(any(PatientEducationQuestion.class))).thenAnswer(invocation -> {
            PatientEducationQuestion saved = invocation.getArgument(0);
            saved.setId(UUID.randomUUID());
            return saved;
        });

        // When
        PatientEducationQuestionResponseDTO result = service.submitQuestion(patientId, requestDTO, hospitalId);

        // Then
        assertThat(result).isNotNull();
        assertThat(result.getQuestionText()).isEqualTo("What should I eat during pregnancy?");
        assertThat(result.getIsAnswered()).isFalse();
        verify(questionRepository).save(any(PatientEducationQuestion.class));
    }

    @Test
    void submitQuestion_shouldFailDiagnosablyWhenTheMapperYieldsNothing() {
        // The service dereferences the mapper result immediately. MapStruct maps
        // a null source to a null result, so a null here means no payload ever
        // reached the service — a programming error, which must surface as
        // something readable rather than an NPE on the next line.
        PatientEducationQuestionMapper nullingMapper = mock(PatientEducationQuestionMapper.class);
        PatientEducationServiceImpl serviceWithNullingMapper = new PatientEducationServiceImpl(
            resourceRepository, progressRepository, documentationRepository, questionRepository,
            patientRepository, patientRegistrationGuard, staffRepository, hospitalRepository, encounterRepository,
            progressWrites, recordReadScope, resourceMapper, progressMapper, documentationMapper, nullingMapper);

        PatientEducationQuestionRequestDTO requestDTO = PatientEducationQuestionRequestDTO.builder()
            .questionText("Anything")
            .build();
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(nullingMapper.toEntity(requestDTO)).thenReturn(null);

        assertThatThrownBy(() ->
            serviceWithNullingMapper.submitQuestion(patientId, requestDTO, hospitalId))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("question payload");

        verify(questionRepository, never()).save(any(PatientEducationQuestion.class));
    }

    @Test
    void answerQuestion_shouldUpdateQuestionWithAnswer() {
        // Given
        UUID questionId = UUID.randomUUID();
        PatientEducationQuestion question = PatientEducationQuestion.builder()
            .patientId(patientId)
            .hospitalId(hospitalId)
            .question("What should I eat?")
            .isAnswered(false)
            .build();
        question.setId(questionId);

        String answerText = "Eat a balanced diet with plenty of fruits and vegetables.";

        when(questionRepository.findById(questionId)).thenReturn(Optional.of(question));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(questionRepository.save(any(PatientEducationQuestion.class))).thenAnswer(i -> i.getArgument(0));

        // When
        PatientEducationQuestionResponseDTO result = service.answerQuestion(questionId, answerText, staffId);

        // Then
        assertThat(result).isNotNull();
        assertThat(result.getIsAnswered()).isTrue();
        ArgumentCaptor<PatientEducationQuestion> captor = ArgumentCaptor.forClass(PatientEducationQuestion.class);
        verify(questionRepository).save(captor.capture());
        assertThat(captor.getValue().getAnswer()).isEqualTo(answerText);
        assertThat(captor.getValue().getAnsweredAt()).isNotNull();
    }

    @Test
    void getUnansweredQuestions_shouldReturnOnlyUnansweredQuestions() {
        // Given
        PatientEducationQuestion unansweredQuestion = PatientEducationQuestion.builder()
            .patientId(patientId)
            .hospitalId(hospitalId)
            .question("Unanswered question")
            .isAnswered(false)
            .build();
        unansweredQuestion.setId(UUID.randomUUID());

        when(questionRepository.findByIsAnsweredFalseAndHospitalIdOrderByIsUrgentDescCreatedAtDesc(hospitalId))
            .thenReturn(List.of(unansweredQuestion));

        // When
        List<PatientEducationQuestionResponseDTO> results = service.getUnansweredQuestions(hospitalId);

        // Then
        assertThat(results).hasSize(1);
        assertThat(results.get(0).getIsAnswered()).isFalse();
    }

    @Test
    void getUrgentQuestions_shouldReturnOnlyUrgentQuestions() {
        // Given
        PatientEducationQuestion urgentQuestion = PatientEducationQuestion.builder()
            .patientId(patientId)
            .hospitalId(hospitalId)
            .question("Urgent question")
            .isUrgent(true)
            .isAnswered(false)
            .build();
        urgentQuestion.setId(UUID.randomUUID());

        when(questionRepository.findByHospitalIdAndIsUrgentTrueAndIsAnsweredFalseOrderByCreatedAtAsc(hospitalId))
            .thenReturn(List.of(urgentQuestion));

        // When
        List<PatientEducationQuestionResponseDTO> results = service.getUrgentQuestions(hospitalId);

        // Then
        assertThat(results).hasSize(1);
        assertThat(results.get(0).getIsUrgent()).isTrue();
    }

    @Test
    void getQuestionsRequiringAppointment_shouldReturnFollowUpItems() {
        // Given
        PatientEducationQuestion needsAppointment = PatientEducationQuestion.builder()
            .patientId(patientId)
            .hospitalId(hospitalId)
            .question("Follow-up needed")
            .isAnswered(false)
            .requiresInPersonDiscussion(true)
            .appointmentScheduled(false)
            .build();
        needsAppointment.setId(UUID.randomUUID());

        when(questionRepository.findUnansweredRequiringAppointment(hospitalId))
            .thenReturn(List.of(needsAppointment));

        // When
        List<PatientEducationQuestionResponseDTO> results = service.getQuestionsRequiringAppointment(hospitalId);

        // Then
        assertThat(results).hasSize(1);
        PatientEducationQuestionResponseDTO dto = results.get(0);
        assertThat(dto.getRequiresInPersonDiscussion()).isTrue();
        assertThat(dto.getAppointmentScheduled()).isFalse();
    }

    @Test
    void updateQuestion_shouldApplyRequestValues() {
        // Given
        UUID questionId = UUID.randomUUID();
        PatientEducationQuestion existing = PatientEducationQuestion.builder()
            .patientId(patientId)
            .hospitalId(hospitalId)
            .question("Original question")
            .isUrgent(false)
            .build();
        existing.setId(questionId);

        PatientEducationQuestionRequestDTO requestDTO = PatientEducationQuestionRequestDTO.builder()
            .questionText("Updated question text")
            .isUrgent(true)
            .requiresInPersonDiscussion(true)
            .build();

        when(questionRepository.findById(questionId)).thenReturn(Optional.of(existing));
        when(questionRepository.save(existing)).thenReturn(existing);

        // When
        PatientEducationQuestionResponseDTO result = service.updateQuestion(questionId, requestDTO);

        // Then
        verify(questionRepository).save(existing);
        assertThat(result.getQuestionText()).isEqualTo("Updated question text");
        assertThat(existing.getIsUrgent()).isTrue();
        assertThat(existing.getRequiresInPersonDiscussion()).isTrue();
    }

    @Test
    void questionLookups_shouldReturnMappedDtos() {
        // Given
        UUID questionId = UUID.randomUUID();
        PatientEducationQuestion question = PatientEducationQuestion.builder()
            .patientId(patientId)
            .hospitalId(hospitalId)
            .question("Follow-up question")
            .build();
        question.setId(questionId);

        when(questionRepository.findById(questionId)).thenReturn(Optional.of(question));
        when(questionRepository.findByPatientIdOrderByCreatedAtDesc(patientId)).thenReturn(List.of(question));

        // When
        PatientEducationQuestionResponseDTO byId = service.getQuestionById(questionId);
        List<PatientEducationQuestionResponseDTO> byPatient = service.getPatientQuestions(patientId);

        // Then
        assertThat(byId.getQuestionText()).isEqualTo("Follow-up question");
        assertThat(byPatient).hasSize(1);
        assertThat(byPatient.get(0).getQuestionText()).isEqualTo("Follow-up question");
    }

    // ==================== Visit Documentation Tests ====================

    @Test
    void documentationRequiresTheSelectedEncounter() {
        UUID accountId = UUID.randomUUID();
        var encounter = new Encounter();
        encounter.setId(UUID.randomUUID());
        encounter.setHospital(hospital);
        var other = new com.example.hms.model.Patient();
        other.setId(UUID.randomUUID());
        encounter.setPatient(other);
        var request = VisitEducationDocumentationRequestDTO.builder()
            .encounterId(encounter.getId()).patientId(patientId).build();
        when(staffRepository.findByUserIdAndHospitalId(accountId, hospitalId)).thenReturn(Optional.of(staff));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(encounterRepository.findById(encounter.getId())).thenReturn(Optional.of(encounter));
        org.junit.jupiter.api.Assertions.assertThrows(ResourceNotFoundException.class,
            () -> service.documentVisitEducation(accountId, request, hospitalId));
        org.mockito.Mockito.verifyNoInteractions(documentationRepository);
    }

    @Test
    void documentVisitEducation_shouldCreateDocumentation() {
        // Given
        UUID encounterId = UUID.randomUUID();
        Encounter encounter = new Encounter();
        encounter.setId(encounterId);

        VisitEducationDocumentationRequestDTO requestDTO = VisitEducationDocumentationRequestDTO.builder()
            .encounterId(encounterId)
            .patientId(patientId)
            .category(EducationCategory.NUTRITION)
            .topicDiscussed("Nutrition counseling")
            .discussionNotes("Gestational diabetes prevention")
            .nutritionDiscussed(true)
            .warningSignsDiscussed(true)
            .build();

        UUID accountId = UUID.randomUUID();
        when(staffRepository.findByUserIdAndHospitalId(accountId, hospitalId)).thenReturn(Optional.of(staff));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        encounter.setHospital(hospital);
        encounter.setPatient(patient);
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(documentationRepository.save(any(VisitEducationDocumentation.class))).thenAnswer(invocation -> {
            VisitEducationDocumentation saved = invocation.getArgument(0);
            saved.setId(UUID.randomUUID());
            return saved;
        });

        // When
        VisitEducationDocumentationResponseDTO result = service.documentVisitEducation(accountId, requestDTO, hospitalId);

        // Then
        assertThat(result).isNotNull();
        assertThat(result.getNutritionDiscussed()).isTrue();
        assertThat(result.getWarningSignsDiscussed()).isTrue();
        verify(documentationRepository).save(any(VisitEducationDocumentation.class));
    }

    @Test
    void updateVisitDocumentation_shouldPersistUpdates() {
        // Given
        UUID documentationId = UUID.randomUUID();
        VisitEducationDocumentation existing = VisitEducationDocumentation.builder()
            .patientId(patientId)
            .hospitalId(hospitalId)
            .topicDiscussed("Original topic")
            .discussionNotes("Original notes")
            .build();
        existing.setId(documentationId);

        VisitEducationDocumentationRequestDTO requestDTO = VisitEducationDocumentationRequestDTO.builder()
            .topicDiscussed("Updated topic")
            .discussionNotes("Refreshed notes")
            .build();

        when(documentationRepository.findById(documentationId)).thenReturn(Optional.of(existing));
        when(documentationRepository.save(existing)).thenReturn(existing);

        // When
        VisitEducationDocumentationResponseDTO result = service.updateVisitDocumentation(documentationId, requestDTO);

        // Then
        verify(documentationRepository).save(existing);
        assertThat(result.getTopicDiscussed()).isEqualTo("Updated topic");
        assertThat(existing.getDiscussionNotes()).isEqualTo("Refreshed notes");
    }

    @Test
    void visitDocumentationLookups_shouldReturnMappedDtos() {
        // Given
        UUID documentationId = UUID.randomUUID();
        VisitEducationDocumentation documentation = VisitEducationDocumentation.builder()
            .patientId(patientId)
            .hospitalId(hospitalId)
            .topicDiscussed("Discharge planning")
            .build();
        documentation.setId(documentationId);

        when(documentationRepository.findById(documentationId)).thenReturn(Optional.of(documentation));
        when(documentationRepository.findByPatientIdOrderByCreatedAtDesc(patientId)).thenReturn(List.of(documentation));

        // When
        VisitEducationDocumentationResponseDTO byId = service.getVisitDocumentationById(documentationId);
        List<VisitEducationDocumentationResponseDTO> byPatient = service.getPatientVisitDocumentation(patientId);

        // Then
        assertThat(byId.getTopicDiscussed()).isEqualTo("Discharge planning");
        assertThat(byPatient).hasSize(1);
        assertThat(byPatient.get(0).getTopicDiscussed()).isEqualTo("Discharge planning");
    }

    @Test
    void hasDiscussedCategory_shouldReturnTrueWhenCategoryDiscussed() {
        // Given
        when(documentationRepository.hasDiscussedCategory(patientId, EducationCategory.NUTRITION))
            .thenReturn(true);

        // When
        boolean result = service.hasDiscussedCategory(patientId, EducationCategory.NUTRITION);

        // Then
        assertThat(result).isTrue();
    }

    @Test
    void hasDiscussedCategory_shouldReturnFalseWhenCategoryNotDiscussed() {
        // Given
        when(documentationRepository.hasDiscussedCategory(patientId, EducationCategory.EXERCISE))
            .thenReturn(false);

        // When
        boolean result = service.hasDiscussedCategory(patientId, EducationCategory.EXERCISE);

        // Then
        assertThat(result).isFalse();
    }

    @Test
    void getRecentProviderDocumentation_shouldUseLookbackWindow() {
        // Given
        VisitEducationDocumentation doc = VisitEducationDocumentation.builder()
            .patientId(patientId)
            .hospitalId(hospitalId)
            .staffId(staffId)
            .topicDiscussed("Nutrition")
            .build();
        doc.setId(UUID.randomUUID());

        when(documentationRepository.findRecentByProvider(eq(staffId), any(LocalDateTime.class)))
            .thenReturn(List.of(doc));

        // When
        UUID accountId = UUID.randomUUID();
        when(staffRepository.findByUserIdAndHospitalId(accountId, hospitalId)).thenReturn(Optional.of(staff));
        List<VisitEducationDocumentationResponseDTO> results = service.getRecentProviderDocumentation(accountId, hospitalId, 7);

        // Then
        assertThat(results).hasSize(1);
        assertThat(results.get(0).getTopicDiscussed()).isEqualTo("Nutrition");
        verify(documentationRepository).findRecentByProvider(eq(staffId), any(LocalDateTime.class));
    }

    // ---- Super-admin global view (null hospital scope) ----

    @Test
    void getAllResources_nullHospitalListsAcrossAllHospitals() {
        when(resourceRepository.findByIsActiveTrueOrderByCreatedAtDesc())
            .thenReturn(List.of(resource));

        List<EducationResourceResponseDTO> results = service.getAllResources(null);

        assertThat(results).hasSize(1);
        verify(resourceRepository).findByIsActiveTrueOrderByCreatedAtDesc();
        verify(resourceRepository, never())
            .findByHospitalIdAndIsActiveTrueOrderByCreatedAtDesc(any());
    }

    @Test
    void getUnansweredQuestions_nullHospitalListsAcrossAllHospitals() {
        when(questionRepository.findByIsAnsweredFalseOrderByIsUrgentDescCreatedAtDesc())
            .thenReturn(List.of());

        assertThat(service.getUnansweredQuestions(null)).isEmpty();
        verify(questionRepository).findByIsAnsweredFalseOrderByIsUrgentDescCreatedAtDesc();
        verify(questionRepository, never())
            .findByIsAnsweredFalseAndHospitalIdOrderByIsUrgentDescCreatedAtDesc(any());
    }

    // ---- The hospital check of the reads ----

    @Test
    void readsByIdAnswerAsUnknownForARowOfAnotherHospital() {
        UUID elsewhere = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        PatientEducationProgress progress = PatientEducationProgress.builder()
            .patientId(patientId).resourceId(resourceId).hospitalId(elsewhere).build();
        VisitEducationDocumentation note = VisitEducationDocumentation.builder()
            .patientId(patientId).hospitalId(elsewhere).staffId(staffId).topicDiscussed("Nutrition").build();
        PatientEducationQuestion question = PatientEducationQuestion.builder()
            .patientId(patientId).hospitalId(elsewhere).question("Anything").build();
        when(progressRepository.findById(id)).thenReturn(Optional.of(progress));
        when(documentationRepository.findById(id)).thenReturn(Optional.of(note));
        when(questionRepository.findById(id)).thenReturn(Optional.of(question));

        assertThatThrownBy(() -> service.getProgressById(id)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.getVisitDocumentationById(id)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.getQuestionById(id)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void patientReadsOpenThePatientFirstAndKeepToTheActingHospitalsRows() {
        UUID elsewhere = UUID.randomUUID();
        when(recordReadScope.requirePatient(patientId)).thenReturn(hospitalId);
        PatientEducationProgress here = PatientEducationProgress.builder()
            .patientId(patientId).resourceId(resourceId).hospitalId(hospitalId).progressPercentage(100).build();
        PatientEducationProgress there = PatientEducationProgress.builder()
            .patientId(patientId).resourceId(resourceId).hospitalId(elsewhere).progressPercentage(40).build();
        VisitEducationDocumentation noteThere = VisitEducationDocumentation.builder()
            .patientId(patientId).hospitalId(elsewhere).staffId(staffId).topicDiscussed("Nutrition").build();
        PatientEducationQuestion questionThere = PatientEducationQuestion.builder()
            .patientId(patientId).hospitalId(elsewhere).question("Anything").build();
        when(progressRepository.findByPatientIdOrderByLastAccessedAtDesc(patientId)).thenReturn(List.of(here, there));
        when(progressRepository.findInProgressResources(patientId)).thenReturn(List.of(there));
        when(progressRepository.findCompletedResources(patientId)).thenReturn(List.of(here, there));
        when(documentationRepository.findByPatientIdOrderByCreatedAtDesc(patientId)).thenReturn(List.of(noteThere));
        when(documentationRepository.findByPatientIdAndCategoryOrderByCreatedAtDesc(patientId, EducationCategory.NUTRITION))
            .thenReturn(List.of(noteThere));
        when(questionRepository.findByPatientIdOrderByCreatedAtDesc(patientId)).thenReturn(List.of(questionThere));

        assertThat(service.getPatientProgress(patientId)).extracting(PatientEducationProgressResponseDTO::getProgressPercentage)
            .containsExactly(100);
        assertThat(service.getInProgressResources(patientId)).isEmpty();
        assertThat(service.getCompletedResources(patientId)).hasSize(1);
        assertThat(service.countCompletedResources(patientId)).isEqualTo(1L);
        assertThat(service.getPatientVisitDocumentation(patientId)).isEmpty();
        assertThat(service.hasDiscussedCategory(patientId, EducationCategory.NUTRITION)).isFalse();
        assertThat(service.getPatientQuestions(patientId)).isEmpty();
        verify(recordReadScope, org.mockito.Mockito.times(7)).requirePatient(patientId);
    }

    @Test
    void aPatientTheActingHospitalCannotOpenIsRefusedBeforeAnyRowIsRead() {
        when(recordReadScope.requirePatient(patientId))
            .thenThrow(new ResourceNotFoundException("patient.notFound", patientId));

        assertThatThrownBy(() -> service.getPatientProgress(patientId)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.countCompletedResources(patientId)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.hasDiscussedCategory(patientId, EducationCategory.NUTRITION))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.getPatientQuestions(patientId)).isInstanceOf(ResourceNotFoundException.class);
        org.mockito.Mockito.verifyNoInteractions(progressRepository, documentationRepository, questionRepository);
    }
}
