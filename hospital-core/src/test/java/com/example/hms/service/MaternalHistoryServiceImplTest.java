package com.example.hms.service;

import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.MaternalHistoryMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.MaternalHistory;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.payload.dto.clinical.MaternalHistoryRequestDTO;
import com.example.hms.payload.dto.clinical.MaternalHistoryResponseDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.MaternalHistoryRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.service.impl.MaternalHistoryServiceImpl;
import com.example.hms.utility.MessageUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.StaticMessageSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import java.util.Map;
import java.util.Set;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import org.junit.jupiter.api.AfterEach;

@ExtendWith(MockitoExtension.class)
class MaternalHistoryServiceImplTest {

    @Mock
    private com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;

    @Mock
    private MaternalHistoryRepository maternalHistoryRepository;

    @Mock
    private PatientRepository patientRepository;

    @Mock
    private HospitalRepository hospitalRepository;

    @Mock
    private StaffRepository staffRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private MaternalHistoryMapper maternalHistoryMapper;

    @Mock
    private com.example.hms.service.recordaccess.RecordAccessPolicy recordAccessPolicy;
    @Mock
    private com.example.hms.service.recordaccess.CrossHospitalReachRecorder reachRecorder;

    @Mock
    private com.example.hms.repository.DeliveryRecordRepository deliveryRecordRepository;

    @Mock
    private com.example.hms.service.support.RecordReadScope recordReadScope;

    @InjectMocks
    private MaternalHistoryServiceImpl maternalHistoryService;

    private UUID patientId;
    private UUID hospitalId;
    private UUID userId;
    private UUID staffId;
    private String username;
    private Patient patient;
    private Hospital hospital;
    private User user;
    private Staff staff;
    private MaternalHistory maternalHistory;
    private MaternalHistoryRequestDTO requestDTO;
    private MaternalHistoryResponseDTO responseDTO;

    @BeforeEach
    void setUp() {
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        MessageUtil.setMessageSource(null);
        StaticMessageSource messageSource = new StaticMessageSource();
        messageSource.addMessage("maternalHistory.notFoundById", Locale.ENGLISH, "Maternal history not found with ID: {0}");
        messageSource.addMessage("maternalHistory.versionNotFound", Locale.ENGLISH, "Maternal history version {0} not found for patient ID: {1}");
        messageSource.addMessage("maternalHistory.noneForPatient", Locale.ENGLISH, "No maternal history found for patient ID: {0}");
        messageSource.addMessage("patient.notFoundWithId", Locale.ENGLISH, "Patient not found with ID: {0}");
        messageSource.addMessage("hospital.notFoundWithId", Locale.ENGLISH, "Hospital not found with ID: {0}");
        messageSource.addMessage("user.notFoundByUsername", Locale.ENGLISH, "User not found with username: {0}");
        messageSource.addMessage("staff.notFoundForUserHospital", Locale.ENGLISH, "Staff member not found for user: {0} in hospital: {1}");
        MessageUtil.setMessageSource(messageSource);

        // The caller may read the rows these tests build, unless a test says otherwise.
        org.mockito.Mockito.lenient().when(recordReadScope.admits(any(), any(), any())).thenReturn(true);

        patientId = UUID.randomUUID();
        hospitalId = UUID.randomUUID();
        userId = UUID.randomUUID();
        staffId = UUID.randomUUID();
        username = "doctor1";

        patient = new Patient();
        patient.setId(patientId);
        patient.setFirstName("Jane");
        patient.setLastName("Doe");

        hospital = new Hospital();
        hospital.setId(hospitalId);
        hospital.setName("Test Hospital");

        user = new User();
        user.setId(userId);
        user.setUsername(username);

        staff = new Staff();
        staff.setId(staffId);
        staff.setUser(user);
        staff.setHospital(hospital);

        maternalHistory = MaternalHistory.builder()
                .patient(patient)
                .hospital(hospital)
                .recordedBy(staff)
                .recordedDate(LocalDateTime.now())
                .versionNumber(1)
                .gravida(2)
                .para(1)
                .dataComplete(true)
                .reviewedByProvider(false)
                .build();
        // Manually set ID for testing since BaseEntity auto-generates it
        maternalHistory.setId(UUID.randomUUID());

        requestDTO = MaternalHistoryRequestDTO.builder()
                .patientId(patientId)
                .hospitalId(hospitalId)
                .recordedByStaffId(staffId)
                .recordedDate(LocalDateTime.now())
                .dataComplete(true)
                .build();

        responseDTO = MaternalHistoryResponseDTO.builder()
                .id(maternalHistory.getId())
                .patientId(patientId)
                .hospitalId(hospitalId)
                .versionNumber(1)
                .build();
    }

    @Test
    void createMaternalHistory_shouldCreateSuccessfully() {
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findByUsername(username)).thenReturn(Optional.of(user));
        when(staffRepository.findByUserIdAndHospitalId(userId, hospitalId)).thenReturn(Optional.of(staff));
        when(maternalHistoryRepository.existsByPatient_Id(patientId)).thenReturn(false);
        when(maternalHistoryRepository.save(any(MaternalHistory.class))).thenReturn(maternalHistory);
        when(maternalHistoryMapper.toResponseDTO(any(MaternalHistory.class))).thenReturn(responseDTO);

        MaternalHistoryResponseDTO result = maternalHistoryService.createMaternalHistory(requestDTO, username);

        assertThat(result).isNotNull();
        assertThat(result.getPatientId()).isEqualTo(patientId);
        assertThat(result.getVersionNumber()).isEqualTo(1);

        ArgumentCaptor<MaternalHistory> captor = ArgumentCaptor.forClass(MaternalHistory.class);
        verify(maternalHistoryRepository).save(captor.capture());
        assertThat(captor.getValue().getPatient()).isEqualTo(patient);
        assertThat(captor.getValue().getHospital()).isEqualTo(hospital);
        assertThat(captor.getValue().getVersionNumber()).isEqualTo(1);
    }

    @Test
    void createMaternalHistory_shouldThrowExceptionWhenPatientNotFound() {
        when(patientRepository.findById(patientId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> maternalHistoryService.createMaternalHistory(requestDTO, username))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Patient not found");

        verify(maternalHistoryRepository, never()).save(any());
    }

    @Test
    void createMaternalHistory_shouldThrowExceptionWhenHospitalNotFound() {
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> maternalHistoryService.createMaternalHistory(requestDTO, username))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Hospital not found");

        verify(maternalHistoryRepository, never()).save(any());
    }

    @Test
    void createMaternalHistory_shouldThrowExceptionWhenMaternalHistoryAlreadyExists() {
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(maternalHistoryRepository.existsByPatient_Id(patientId)).thenReturn(true);

        // QA D826: 409 on patientId with a bundle key (translated by the
        // conflict handler), not a 400 in English the FR/ES form showed as is.
        assertThatThrownBy(() -> maternalHistoryService.createMaternalHistory(requestDTO, username))
                .isInstanceOf(com.example.hms.exception.ConflictException.class)
                .hasMessage("patientId:maternalHistory.alreadyExists");

        verify(maternalHistoryRepository, never()).save(any());
    }

    @Test
    void qaD826_duplicateAndPatientChangeMessagesAreTranslated() {
        org.springframework.context.support.ResourceBundleMessageSource bundle =
                new org.springframework.context.support.ResourceBundleMessageSource();
        bundle.setBasename("i18n/messages-maternity");
        bundle.setDefaultEncoding("UTF-8");
        bundle.setFallbackToSystemLocale(false);
        assertThat(bundle.getMessage("maternalHistory.alreadyExists", null, java.util.Locale.FRENCH))
                .startsWith("Cette patiente a déjà un historique maternel");
        assertThat(bundle.getMessage("maternalHistory.alreadyExists", null, java.util.Locale.forLanguageTag("es")))
                .startsWith("Esta paciente ya tiene un historial materno");
        assertThat(bundle.getMessage("maternalHistory.patientChange", null, java.util.Locale.FRENCH))
                .contains("autre patiente");
        assertThat(bundle.getMessage("maternalHistory.patientChange", null, java.util.Locale.forLanguageTag("es")))
                .contains("otra paciente");
    }

    @Test
    void updateMaternalHistory_shouldCreateNewVersion() {
        UUID existingId = UUID.randomUUID();
        MaternalHistory existingHistory = MaternalHistory.builder()
                .patient(patient)
                .hospital(hospital)
                .versionNumber(1)
                .build();
        existingHistory.setId(existingId);

        MaternalHistory newVersion = MaternalHistory.builder()
                .patient(patient)
                .hospital(hospital)
                .versionNumber(2)
                .build();
        newVersion.setId(UUID.randomUUID());

        when(maternalHistoryRepository.findById(existingId)).thenReturn(Optional.of(existingHistory));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findByUsername(username)).thenReturn(Optional.of(user));
        when(staffRepository.findByUserIdAndHospitalId(userId, hospitalId)).thenReturn(Optional.of(staff));
        when(maternalHistoryRepository.findMaxVersionByPatientId(patientId)).thenReturn(1);
        when(maternalHistoryRepository.save(any(MaternalHistory.class))).thenReturn(newVersion);
        when(maternalHistoryMapper.toResponseDTO(any(MaternalHistory.class))).thenReturn(responseDTO);

        MaternalHistoryResponseDTO result = maternalHistoryService.updateMaternalHistory(existingId, requestDTO, username);

        assertThat(result).isNotNull();

        ArgumentCaptor<MaternalHistory> captor = ArgumentCaptor.forClass(MaternalHistory.class);
        verify(maternalHistoryRepository).save(captor.capture());
        assertThat(captor.getValue().getVersionNumber()).isEqualTo(2);
    }

    @Test
    void updateMaternalHistory_shouldThrowExceptionWhenNotFound() {
        UUID existingId = UUID.randomUUID();
        when(maternalHistoryRepository.findById(existingId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> maternalHistoryService.updateMaternalHistory(existingId, requestDTO, username))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Maternal history not found");
    }

    @Test
    void updateMaternalHistory_shouldThrowExceptionWhenPatientIdChanges() {
        UUID existingId = UUID.randomUUID();
        Patient differentPatient = new Patient();
        differentPatient.setId(UUID.randomUUID());

        MaternalHistory existingHistory = MaternalHistory.builder()
                .patient(differentPatient)
                .hospital(hospital)
                .versionNumber(1)
                .build();
        existingHistory.setId(existingId);

        when(maternalHistoryRepository.findById(existingId)).thenReturn(Optional.of(existingHistory));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));

        assertThatThrownBy(() -> maternalHistoryService.updateMaternalHistory(existingId, requestDTO, username))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("maternalHistory.patientChange");
    }

    @Test
    void getMaternalHistoryById_shouldReturnHistory() {
        UUID historyId = UUID.randomUUID();
        when(maternalHistoryRepository.findById(historyId)).thenReturn(Optional.of(maternalHistory));
        when(maternalHistoryMapper.toResponseDTO(maternalHistory)).thenReturn(responseDTO);

        MaternalHistoryResponseDTO result = maternalHistoryService.getMaternalHistoryById(historyId, username);

        assertThat(result).isNotNull().isEqualTo(responseDTO);
    }

    /** A history the caller's hospital may not read answers exactly as an id nobody holds. */
    @Test
    void getMaternalHistoryById_answersAsUnknownWhenTheHospitalMayNotReadIt() {
        UUID historyId = UUID.randomUUID();
        maternalHistory.setHospital(hospital);
        maternalHistory.setPatient(patient);
        when(maternalHistoryRepository.findById(historyId)).thenReturn(Optional.of(maternalHistory));
        when(recordReadScope.admits(eq(hospitalId), eq(patientId), anyString())).thenReturn(false);

        assertThatThrownBy(() -> maternalHistoryService.getMaternalHistoryById(historyId, username))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessage("Maternal history not found with ID: " + historyId);
        verify(maternalHistoryMapper, never()).toResponseDTO(any());
    }

    @Test
    void getMaternalHistoryByPatientIdAndVersion_answersAsUnknownWhenTheHospitalMayNotReadIt() {
        maternalHistory.setHospital(hospital);
        maternalHistory.setPatient(patient);
        when(maternalHistoryRepository.findByPatientIdAndVersion(patientId, 1)).thenReturn(Optional.of(maternalHistory));
        when(recordReadScope.admits(eq(hospitalId), eq(patientId), anyString())).thenReturn(false);

        assertThatThrownBy(() -> maternalHistoryService.getMaternalHistoryByPatientIdAndVersion(patientId, 1, username))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessage("Maternal history version 1 not found for patient ID: " + patientId);
        verify(maternalHistoryMapper, never()).toResponseDTO(any());
    }

    @Test
    void getMaternalHistoryByDateRange_leavesOutWhatTheHospitalMayNotRead() {
        LocalDateTime startDate = LocalDateTime.now().minusDays(7);
        LocalDateTime endDate = LocalDateTime.now();
        maternalHistory.setHospital(hospital);
        maternalHistory.setPatient(patient);
        when(maternalHistoryRepository.findByPatientIdAndDateRange(patientId, startDate, endDate))
                .thenReturn(List.of(maternalHistory));
        when(recordReadScope.admits(eq(hospitalId), eq(patientId), anyString())).thenReturn(false);

        assertThat(maternalHistoryService.getMaternalHistoryByDateRange(patientId, startDate, endDate, username))
                .isEmpty();
    }

    @Test
    void getMaternalHistoryById_shouldThrowExceptionWhenNotFound() {
        UUID historyId = UUID.randomUUID();
        when(maternalHistoryRepository.findById(historyId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> maternalHistoryService.getMaternalHistoryById(historyId, username))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Maternal history not found");
    }

    @Test
    void getCurrentMaternalHistoryByPatientId_shouldReturnCurrentVersion() {
        when(maternalHistoryRepository.findCurrentByPatientId(patientId)).thenReturn(Optional.of(maternalHistory));
        when(maternalHistoryMapper.toResponseDTO(maternalHistory)).thenReturn(responseDTO);

        MaternalHistoryResponseDTO result = maternalHistoryService.getCurrentMaternalHistoryByPatientId(patientId, username);

        assertThat(result).isNotNull().isEqualTo(responseDTO);
    }

    /**
     * QA D1082 (round 18): this used to expect a ResourceNotFoundException
     * (404 on every chart of a woman with no history). None is an answer now:
     * null, which the controller sends as 204.
     */
    @Test
    void getCurrentMaternalHistoryByPatientId_returnsNullWhenThereIsNone() {
        when(maternalHistoryRepository.findCurrentByPatientId(patientId)).thenReturn(Optional.empty());

        assertThat(maternalHistoryService.getCurrentMaternalHistoryByPatientId(patientId, username)).isNull();
    }

    /** QA D1067: a delivery at or after the pregnancy's LMP ends it, on every read. */
    @Test
    void d1067_aDeliveryAfterTheLmpMarksThePregnancyOver() {
        maternalHistory.setLastMenstrualPeriod(java.time.LocalDate.now().minusWeeks(40));
        LocalDateTime birth = LocalDateTime.now().minusDays(1);
        com.example.hms.model.labor.DeliveryRecord delivery = new com.example.hms.model.labor.DeliveryRecord();
        delivery.setBirthDateTime(birth);
        MaternalHistoryResponseDTO dto = new MaternalHistoryResponseDTO();
        when(maternalHistoryRepository.findCurrentByPatientId(patientId)).thenReturn(Optional.of(maternalHistory));
        when(maternalHistoryMapper.toResponseDTO(maternalHistory)).thenReturn(dto);
        when(deliveryRecordRepository.findFirstByPatient_IdAndHospital_IdAndBirthDateTimeGreaterThanEqualOrderByBirthDateTimeDesc(
            patientId, hospitalId, maternalHistory.getLastMenstrualPeriod().atStartOfDay())).thenReturn(Optional.of(delivery));

        assertThat(maternalHistoryService.getCurrentMaternalHistoryByPatientId(patientId, username).getDeliveredAt())
            .isEqualTo(birth);
    }

    @Test
    void d1067_noDeliveryLeavesThePregnancyOngoing() {
        maternalHistory.setLastMenstrualPeriod(java.time.LocalDate.now().minusWeeks(20));
        MaternalHistoryResponseDTO dto = new MaternalHistoryResponseDTO();
        when(maternalHistoryRepository.findCurrentByPatientId(patientId)).thenReturn(Optional.of(maternalHistory));
        when(maternalHistoryMapper.toResponseDTO(maternalHistory)).thenReturn(dto);

        assertThat(maternalHistoryService.getCurrentMaternalHistoryByPatientId(patientId, username).getDeliveredAt())
            .isNull();
    }

    @Test
    void d1067_withoutAnLmpThePregnancyStartsATermBeforeTheDueDate() {
        maternalHistory.setLastMenstrualPeriod(null);
        java.time.LocalDate due = java.time.LocalDate.now().plusDays(3);
        maternalHistory.setEstimatedDueDate(due);
        when(maternalHistoryRepository.findCurrentByPatientId(patientId)).thenReturn(Optional.of(maternalHistory));
        when(maternalHistoryMapper.toResponseDTO(maternalHistory)).thenReturn(new MaternalHistoryResponseDTO());

        maternalHistoryService.getCurrentMaternalHistoryByPatientId(patientId, username);

        verify(deliveryRecordRepository).findFirstByPatient_IdAndHospital_IdAndBirthDateTimeGreaterThanEqualOrderByBirthDateTimeDesc(
            patientId, hospitalId, due.minusDays(280).atStartOfDay());
    }

    @Test
    void getAllVersionsByPatientId_shouldReturnAllVersions() {
        List<MaternalHistory> histories = List.of(maternalHistory);
        when(maternalHistoryRepository.findAllVersionsByPatientId(patientId)).thenReturn(histories);
        when(maternalHistoryMapper.toResponseDTO(any(MaternalHistory.class))).thenReturn(responseDTO);

        List<MaternalHistoryResponseDTO> result = maternalHistoryService.getAllVersionsByPatientId(patientId, username);

        assertThat(result).hasSize(1);
    }

    @Test
    void getMaternalHistoryByPatientIdAndVersion_shouldReturnSpecificVersion() {
    int versionNumber = 1;
        when(maternalHistoryRepository.findByPatientIdAndVersion(patientId, versionNumber))
                .thenReturn(Optional.of(maternalHistory));
        when(maternalHistoryMapper.toResponseDTO(maternalHistory)).thenReturn(responseDTO);

        MaternalHistoryResponseDTO result = maternalHistoryService
                .getMaternalHistoryByPatientIdAndVersion(patientId, versionNumber, username);

        assertThat(result).isNotNull().isEqualTo(responseDTO);
    }

    @Test
    void getMaternalHistoryByDateRange_shouldReturnFilteredHistory() {
        LocalDateTime startDate = LocalDateTime.now().minusDays(7);
        LocalDateTime endDate = LocalDateTime.now();
        List<MaternalHistory> histories = List.of(maternalHistory);

        when(maternalHistoryRepository.findByPatientIdAndDateRange(patientId, startDate, endDate))
                .thenReturn(histories);
        when(maternalHistoryMapper.toResponseDTO(any(MaternalHistory.class))).thenReturn(responseDTO);

        List<MaternalHistoryResponseDTO> result = maternalHistoryService
                .getMaternalHistoryByDateRange(patientId, startDate, endDate, username);

        assertThat(result).hasSize(1);
    }

    @Test
    void searchMaternalHistory_shouldReturnPagedResults() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<MaternalHistory> page = new PageImpl<>(List.of(maternalHistory));

        when(maternalHistoryRepository.searchMaternalHistory(
                eq(hospitalId), any(), any(), any(), any(), any(), any(), eq(pageable)))
                .thenReturn(page);
        when(maternalHistoryMapper.toResponseDTO(any(MaternalHistory.class))).thenReturn(responseDTO);

        Page<MaternalHistoryResponseDTO> result = maternalHistoryService.searchMaternalHistory(
                hospitalId, null, null, null, null, null, null, pageable, username);

        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void getHighRiskMaternalHistory_shouldReturnHighRiskCases() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<MaternalHistory> page = new PageImpl<>(List.of(maternalHistory));

        when(maternalHistoryRepository.findHighRiskByHospital(hospitalId, pageable)).thenReturn(page);
        when(maternalHistoryMapper.toResponseDTO(any(MaternalHistory.class))).thenReturn(responseDTO);

        Page<MaternalHistoryResponseDTO> result = maternalHistoryService
                .getHighRiskMaternalHistory(hospitalId, pageable, username);

        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void getPendingReview_shouldReturnUnreviewedCases() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<MaternalHistory> page = new PageImpl<>(List.of(maternalHistory));

        when(maternalHistoryRepository.findPendingReviewByHospital(hospitalId, pageable)).thenReturn(page);
        when(maternalHistoryMapper.toResponseDTO(any(MaternalHistory.class))).thenReturn(responseDTO);

        Page<MaternalHistoryResponseDTO> result = maternalHistoryService
                .getPendingReview(hospitalId, pageable, username);

        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void getRequiringSpecialistReferral_shouldReturnReferralCases() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<MaternalHistory> page = new PageImpl<>(List.of(maternalHistory));

        when(maternalHistoryRepository.findRequiringSpecialistReferral(hospitalId, pageable)).thenReturn(page);
        when(maternalHistoryMapper.toResponseDTO(any(MaternalHistory.class))).thenReturn(responseDTO);

        Page<MaternalHistoryResponseDTO> result = maternalHistoryService
                .getRequiringSpecialistReferral(hospitalId, pageable, username);

        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void getWithPsychosocialConcerns_shouldReturnConcernCases() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<MaternalHistory> page = new PageImpl<>(List.of(maternalHistory));

        when(maternalHistoryRepository.findWithPsychosocialConcerns(hospitalId, pageable)).thenReturn(page);
        when(maternalHistoryMapper.toResponseDTO(any(MaternalHistory.class))).thenReturn(responseDTO);

        Page<MaternalHistoryResponseDTO> result = maternalHistoryService
                .getWithPsychosocialConcerns(hospitalId, pageable, username);

        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void markAsReviewed_shouldUpdateReviewStatus() {
        UUID historyId = UUID.randomUUID();
        when(maternalHistoryRepository.findById(historyId)).thenReturn(Optional.of(maternalHistory));
        when(maternalHistoryRepository.save(any(MaternalHistory.class))).thenReturn(maternalHistory);
        when(maternalHistoryMapper.toResponseDTO(maternalHistory)).thenReturn(responseDTO);

        MaternalHistoryResponseDTO result = maternalHistoryService.markAsReviewed(historyId, username);

        assertThat(result).isNotNull();
        ArgumentCaptor<MaternalHistory> captor = ArgumentCaptor.forClass(MaternalHistory.class);
        verify(maternalHistoryRepository).save(captor.capture());
        assertThat(captor.getValue().getReviewedByProvider()).isTrue();
        assertThat(captor.getValue().getReviewTimestamp()).isNotNull();
    }

    @Test
    void deleteMaternalHistory_shouldDeleteSuccessfully() {
        UUID historyId = UUID.randomUUID();
        when(maternalHistoryRepository.findById(historyId)).thenReturn(Optional.of(maternalHistory));
        com.example.hms.security.CallerIdentityTestSupport.actAs(staff, hospital);

        maternalHistoryService.deleteMaternalHistory(historyId, username);

        verify(maternalHistoryRepository).delete(maternalHistory);
    }

    @Test
    void qaD930_aColleagueCannotDeleteTheRecordersHistory() {
        UUID historyId = UUID.randomUUID();
        when(maternalHistoryRepository.findById(historyId)).thenReturn(Optional.of(maternalHistory));
        Staff colleague = new Staff();
        colleague.setId(UUID.randomUUID());
        colleague.setHospital(hospital);
        com.example.hms.security.CallerIdentityTestSupport.actAs(colleague, hospital);

        assertThatThrownBy(() -> maternalHistoryService.deleteMaternalHistory(historyId, "colleague"))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class)
                // QA D1112: the authorship rule, not "act in your own name" (identity.notCaller).
                .satisfies(e -> org.assertj.core.api.Assertions.assertThat(e.getMessage()).containsAnyOf(
                    "maternalHistory.delete.recorderOnly", "Only the clinician who recorded", "Seul le clinicien qui a enregistré"));
        verify(maternalHistoryRepository, never()).delete(any());
        com.example.hms.security.CallerIdentityTestSupport.clear();
    }

    @Test
    void deleteMaternalHistory_shouldThrowExceptionWhenNotFound() {
        UUID historyId = UUID.randomUUID();
        when(maternalHistoryRepository.findById(historyId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> maternalHistoryService.deleteMaternalHistory(historyId, username))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Maternal history not found");

        verify(maternalHistoryRepository, never()).delete(any());
    }

    /** A score equal to the old one is still a new assessment, and a review is not one. */
    @Test
    void theAssessmentDateMovesWithAScoreAndNotWithAReview() {
        UUID historyId = UUID.randomUUID();
        java.time.LocalDateTime longAgo = java.time.LocalDateTime.of(2020, 1, 1, 9, 0);
        maternalHistory.setRiskCategory("HIGH");
        maternalHistory.setRiskAssessedAt(longAgo);
        maternalHistory.setHospital(hospital);
        maternalHistory.setPreeclampsiaHistory(true);
        maternalHistory.setEclampsiaHistory(true);
        maternalHistory.setHellpSyndromeHistory(true);
        when(maternalHistoryRepository.findById(historyId)).thenReturn(Optional.of(maternalHistory));
        when(maternalHistoryRepository.save(any(MaternalHistory.class))).thenReturn(maternalHistory);
        when(maternalHistoryMapper.toResponseDTO(maternalHistory)).thenReturn(responseDTO);

        maternalHistoryService.markAsReviewed(historyId, username);
        assertThat(maternalHistory.getRiskAssessedAt()).isEqualTo(longAgo);

        maternalHistoryService.calculateRiskScore(historyId, username);
        assertThat(maternalHistory.getRiskCategory()).isEqualTo("HIGH");
        assertThat(maternalHistory.getRiskAssessedAt()).isAfter(longAgo);
    }

    /** The score sets the cadence the prenatal planner gives the owning hospital, so it is written only from there. */
    @Test
    void calculateRiskScore_isRefusedAtAnotherHospital() {
        UUID historyId = UUID.randomUUID();
        UUID elsewhere = UUID.randomUUID();
        maternalHistory.setHospital(hospital);
        when(maternalHistoryRepository.findById(historyId)).thenReturn(Optional.of(maternalHistory));
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(userId)
            .activeHospitalId(elsewhere)
            .permittedHospitalIds(Set.of(elsewhere))
            .superAdmin(false)
            .build());

        assertThatThrownBy(() -> maternalHistoryService.calculateRiskScore(historyId, username))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(maternalHistoryRepository, never()).save(any());
    }

    @Test
    void calculateRiskScore_shouldCalculateLowRisk() {
        UUID historyId = UUID.randomUUID();
        maternalHistory.setGestationalDiabetesHistory(false);
        maternalHistory.setPreeclampsiaHistory(false);

        when(maternalHistoryRepository.findById(historyId)).thenReturn(Optional.of(maternalHistory));
        when(maternalHistoryRepository.save(any(MaternalHistory.class))).thenReturn(maternalHistory);
        when(maternalHistoryMapper.toResponseDTO(maternalHistory)).thenReturn(responseDTO);

        MaternalHistoryResponseDTO result = maternalHistoryService.calculateRiskScore(historyId, username);

        assertThat(result).isNotNull();
        ArgumentCaptor<MaternalHistory> captor = ArgumentCaptor.forClass(MaternalHistory.class);
        verify(maternalHistoryRepository).save(captor.capture());
        assertThat(captor.getValue().getRiskCategory()).isEqualTo("LOW");
    }

    @Test
    void calculateRiskScore_shouldCalculateModerateRisk() {
        UUID historyId = UUID.randomUUID();
        maternalHistory.setGestationalDiabetesHistory(true);
        maternalHistory.setPretermLaborHistory(true);
        maternalHistory.setHypertension(true);

        when(maternalHistoryRepository.findById(historyId)).thenReturn(Optional.of(maternalHistory));
        when(maternalHistoryRepository.save(any(MaternalHistory.class))).thenReturn(maternalHistory);
        when(maternalHistoryMapper.toResponseDTO(maternalHistory)).thenReturn(responseDTO);

        maternalHistoryService.calculateRiskScore(historyId, username);

        ArgumentCaptor<MaternalHistory> captor = ArgumentCaptor.forClass(MaternalHistory.class);
        verify(maternalHistoryRepository).save(captor.capture());
        assertThat(captor.getValue().getRiskCategory()).isIn("MODERATE", "HIGH");
    }

    @Test
    void calculateRiskScore_shouldCalculateHighRisk() {
        UUID historyId = UUID.randomUUID();
        maternalHistory.setPreeclampsiaHistory(true);
        maternalHistory.setEclampsiaHistory(true);
        maternalHistory.setHellpSyndromeHistory(true);
        maternalHistory.setCardiacDisease(true);

        when(maternalHistoryRepository.findById(historyId)).thenReturn(Optional.of(maternalHistory));
        when(maternalHistoryRepository.save(any(MaternalHistory.class))).thenReturn(maternalHistory);
        when(maternalHistoryMapper.toResponseDTO(maternalHistory)).thenReturn(responseDTO);

        maternalHistoryService.calculateRiskScore(historyId, username);

        ArgumentCaptor<MaternalHistory> captor = ArgumentCaptor.forClass(MaternalHistory.class);
        verify(maternalHistoryRepository).save(captor.capture());
        assertThat(captor.getValue().getRiskCategory()).isEqualTo("HIGH");
    }

    @Test
    void calculateRiskScore_shouldThrowExceptionWhenNotFound() {
        UUID historyId = UUID.randomUUID();
        when(maternalHistoryRepository.findById(historyId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> maternalHistoryService.calculateRiskScore(historyId, username))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Maternal history not found");
    }

    @AfterEach
    void clearHospitalContext() {
        HospitalContextHolder.clear();
    }

    @Test
    void getCurrentMaternalHistoryFollowsThePatientWhenActingInAHospital() {
        // E9 #59d — the current history recorded at Hôpital B is the one read at
        // Hôpital A when the policy reads B for this patient; accounted.
        UUID otherHospitalId = UUID.randomUUID();
        Hospital other = new Hospital();
        other.setId(otherHospitalId);
        MaternalHistory foreign = MaternalHistory.builder().patient(patient).hospital(other).versionNumber(3).build();
        foreign.setId(UUID.randomUUID());
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(userId)
            .activeHospitalId(hospitalId)
            .permittedHospitalIds(Set.of(hospitalId))
            .superAdmin(false)
            .build());
        when(recordAccessPolicy.readableHospitalIds(userId, patientId, hospitalId)).thenReturn(Set.of(hospitalId, otherHospitalId));
        when(maternalHistoryRepository.findFirstByPatient_IdAndHospital_IdInOrderByVersionNumberDescRecordedDateDesc(
                patientId, Set.of(hospitalId, otherHospitalId))).thenReturn(Optional.of(foreign));
        when(maternalHistoryMapper.toResponseDTO(foreign)).thenReturn(responseDTO);

        assertThat(maternalHistoryService.getCurrentMaternalHistoryByPatientId(patientId, username)).isEqualTo(responseDTO);
        verify(maternalHistoryRepository, never()).findCurrentByPatientId(any());
        verify(reachRecorder).recordReach(eq(patientId), eq(hospitalId), eq(userId), isNull(),
            eq(Map.of(otherHospitalId.toString(), 1L)), anyString());
    }

    @Test
    void getAllVersionsFollowThePatientWhenActingInAHospital() {
        // E9 #59d — every version across the readable set; the foreign one is accounted.
        UUID otherHospitalId = UUID.randomUUID();
        Hospital other = new Hospital();
        other.setId(otherHospitalId);
        MaternalHistory foreign = MaternalHistory.builder().patient(patient).hospital(other).versionNumber(2).build();
        foreign.setId(UUID.randomUUID());
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(userId)
            .activeHospitalId(hospitalId)
            .permittedHospitalIds(Set.of(hospitalId))
            .superAdmin(false)
            .build());
        when(recordAccessPolicy.readableHospitalIds(userId, patientId, hospitalId)).thenReturn(Set.of(hospitalId, otherHospitalId));
        when(maternalHistoryRepository.findByPatient_IdAndHospital_IdInOrderByVersionNumberDescRecordedDateDesc(
                patientId, Set.of(hospitalId, otherHospitalId))).thenReturn(List.of(foreign, maternalHistory));
        when(maternalHistoryMapper.toResponseDTO(any(MaternalHistory.class))).thenReturn(responseDTO);

        assertThat(maternalHistoryService.getAllVersionsByPatientId(patientId, username)).hasSize(2);
        verify(maternalHistoryRepository, never()).findAllVersionsByPatientId(any());
        verify(reachRecorder).recordReach(eq(patientId), eq(hospitalId), eq(userId), isNull(),
            eq(Map.of(otherHospitalId.toString(), 1L)), anyString());
    }

    @Test
    void createMaternalHistory_refusesAPatientRecordedAsMale() {
        // QA D103 (D46 family): a maternal history was saved for a male patient.
        patient.setGender("MALE");
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));

        assertThatThrownBy(() -> maternalHistoryService.createMaternalHistory(requestDTO, username))
                .isInstanceOf(com.example.hms.exception.BusinessException.class);

        verify(maternalHistoryRepository, never()).save(any());
    }

    @Test
    void createMaternalHistory_derivesTheDueDateFromTheLmp() {
        // QA D162 (D104 family): the due date was never derived from the LMP.
        java.time.LocalDate lmp = java.time.LocalDate.now().minusWeeks(10);
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findByUsername(username)).thenReturn(Optional.of(user));
        when(staffRepository.findByUserIdAndHospitalId(userId, hospitalId)).thenReturn(Optional.of(staff));
        when(maternalHistoryRepository.existsByPatient_Id(patientId)).thenReturn(false);
        when(maternalHistoryRepository.save(any(MaternalHistory.class))).thenReturn(maternalHistory);
        org.mockito.Mockito.doAnswer(invocation -> {
            MaternalHistory entity = invocation.getArgument(0);
            entity.setLastMenstrualPeriod(lmp);
            return null;
        }).when(maternalHistoryMapper).updateEntityFromRequest(any(MaternalHistory.class), any());

        maternalHistoryService.createMaternalHistory(requestDTO, username);

        ArgumentCaptor<MaternalHistory> captor = ArgumentCaptor.forClass(MaternalHistory.class);
        verify(maternalHistoryRepository).save(captor.capture());
        assertThat(captor.getValue().getEstimatedDueDate()).isEqualTo(lmp.plusDays(280));
    }

    /* ── QA D809: "G1 P3" was saved; the counts must describe one possible history ── */

    private void realMapping() {
        com.example.hms.mapper.MaternalHistoryMapper real = new com.example.hms.mapper.MaternalHistoryMapper();
        org.mockito.Mockito.lenient().doAnswer(invocation -> {
            real.updateEntityFromRequest(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(maternalHistoryMapper).updateEntityFromRequest(any(MaternalHistory.class), any());
    }

    private void writable() {
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findByUsername(username)).thenReturn(Optional.of(user));
        when(staffRepository.findByUserIdAndHospitalId(userId, hospitalId)).thenReturn(Optional.of(staff));
        realMapping();
    }

    private MaternalHistoryRequestDTO withCounts(Integer gravida, Integer para, Integer abortions) {
        requestDTO.setObstetricHistory(MaternalHistoryRequestDTO.ObstetricHistoryDTO.builder()
            .gravida(gravida).para(para).abortions(abortions).build());
        return requestDTO;
    }

    @Test
    void qaD809ANewHistoryG1P3IsRefusedOnTheParaField() {
        writable();
        when(maternalHistoryRepository.existsByPatient_Id(patientId)).thenReturn(false);
        MaternalHistoryRequestDTO request = withCounts(1, 3, null);

        assertThatThrownBy(() -> maternalHistoryService.createMaternalHistory(request, username))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "obstetricHistory.para")
            .hasFieldOrPropertyWithValue("messageKey", "maternity.obstetric.paraAboveGravida");
        verify(maternalHistoryRepository, never()).save(any());
    }

    @Test
    void qaD809ANewVersionG1P3IsRefusedToo() {
        UUID existingId = UUID.randomUUID();
        MaternalHistory existing = MaternalHistory.builder().patient(patient).hospital(hospital).versionNumber(1).build();
        existing.setId(existingId);
        when(maternalHistoryRepository.findById(existingId)).thenReturn(Optional.of(existing));
        when(maternalHistoryRepository.findMaxVersionByPatientId(patientId)).thenReturn(1);
        writable();
        MaternalHistoryRequestDTO request = withCounts(1, 3, null);

        assertThatThrownBy(() -> maternalHistoryService.updateMaternalHistory(existingId, request, username))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "obstetricHistory.para");
        verify(maternalHistoryRepository, never()).save(any());
    }

    @Test
    void qaD809BirthsPlusAbortionsAboveGravidityAreRefusedOnTheAbortionsField() {
        writable();
        when(maternalHistoryRepository.existsByPatient_Id(patientId)).thenReturn(false);
        MaternalHistoryRequestDTO request = withCounts(3, 1, 3);

        assertThatThrownBy(() -> maternalHistoryService.createMaternalHistory(request, username))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "obstetricHistory.abortions")
            .hasFieldOrPropertyWithValue("messageKey", "maternity.obstetric.outcomesAboveGravida");
    }

    @Test
    void qaD809ConsistentCountsAreSaved() {
        writable();
        when(maternalHistoryRepository.existsByPatient_Id(patientId)).thenReturn(false);
        when(maternalHistoryRepository.save(any(MaternalHistory.class))).thenAnswer(inv -> inv.getArgument(0));
        MaternalHistoryRequestDTO request = withCounts(3, 2, 1);

        maternalHistoryService.createMaternalHistory(request, username);

        ArgumentCaptor<MaternalHistory> captor = ArgumentCaptor.forClass(MaternalHistory.class);
        verify(maternalHistoryRepository).save(captor.capture());
        assertThat(captor.getValue().getGravida()).isEqualTo(3);
        assertThat(captor.getValue().getPara()).isEqualTo(2);
    }

    /** QA D1465, through the service: the three the round reported, on their fields. */
    @Test
    void impossibleValuesAreRefusedOnTheField() {
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findByUsername(username)).thenReturn(Optional.of(user));
        when(staffRepository.findByUserIdAndHospitalId(userId, hospitalId)).thenReturn(Optional.of(staff));
        when(maternalHistoryRepository.existsByPatient_Id(patientId)).thenReturn(false);

        org.mockito.Mockito.doAnswer(call -> {
            com.example.hms.model.MaternalHistory h = call.getArgument(0);
            h.setLastMenstrualPeriod(java.time.LocalDate.of(2026, 6, 10));
            h.setEstimatedDueDate(java.time.LocalDate.of(2026, 1, 10));
            return null;
        }).when(maternalHistoryMapper).updateEntityFromRequest(any(), any());
        assertThatThrownBy(() -> maternalHistoryService.createMaternalHistory(requestDTO, username))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                ex -> org.assertj.core.api.Assertions.assertThat(ex.getField()).isEqualTo("menstrualHistory.estimatedDueDate"));

        org.mockito.Mockito.doAnswer(call -> {
            com.example.hms.model.MaternalHistory h = call.getArgument(0);
            h.setGravida(2);
            h.setPara(1);
            h.setLivingChildren(7);
            return null;
        }).when(maternalHistoryMapper).updateEntityFromRequest(any(), any());
        assertThatThrownBy(() -> maternalHistoryService.createMaternalHistory(requestDTO, username))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                ex -> org.assertj.core.api.Assertions.assertThat(ex.getField()).isEqualTo("obstetricHistory.livingChildren"));
    }
}
