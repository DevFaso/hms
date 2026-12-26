package com.example.hms.service.impl;

import com.example.hms.utility.RoleValidator;
import com.example.hms.service.support.PatientChartAccess;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.SocialHistoryMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientSocialHistory;
import com.example.hms.model.Staff;
import com.example.hms.payload.dto.medicalhistory.SocialHistoryRequestDTO;
import com.example.hms.payload.dto.medicalhistory.SocialHistoryResponseDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.SocialHistoryRepository;
import com.example.hms.repository.StaffRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SocialHistoryServiceImplTest {

    @Mock private SocialHistoryRepository socialHistoryRepository;
    @Mock private PatientRepository patientRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private StaffRepository staffRepository;
    @Mock private SocialHistoryMapper socialHistoryMapper;
    @Mock private PatientChartAccess patientChartAccess;
    @Mock private RoleValidator roleValidator;

    @org.mockito.Mock
    private com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;

    @Mock private com.example.hms.service.support.RecordReadScope recordReadScope;

    @InjectMocks
    private SocialHistoryServiceImpl service;

    private UUID patientId;
    private UUID hospitalId;
    private UUID staffId;
    private UUID historyId;
    private Patient patient;
    private Hospital hospital;
    private Staff staff;

    @BeforeEach
    void setUp() {
        patientId = UUID.randomUUID();
        hospitalId = UUID.randomUUID();
        staffId = UUID.randomUUID();
        historyId = UUID.randomUUID();
        patient = new Patient();
        patient.setId(patientId);
        hospital = Hospital.builder().build();
        hospital.setId(hospitalId);
        staff = new Staff();
        staff.setId(staffId);
        com.example.hms.security.CallerIdentityTestSupport.actAs(staff, hospital);
    }

    @org.junit.jupiter.api.AfterEach
    void clearCallerIdentity() {
        com.example.hms.security.CallerIdentityTestSupport.clear();
    }

    @Test
    void createSocialHistory_success() {
        SocialHistoryRequestDTO dto = new SocialHistoryRequestDTO();
        dto.setPatientId(patientId);
        dto.setHospitalId(hospitalId);
        dto.setRecordedByStaffId(staffId);
        dto.setActive(true);
        dto.setTobaccoUse(false); // QA D1148: a version carries at least one answer

        PatientSocialHistory entity = new PatientSocialHistory();
        entity.setId(historyId);
        SocialHistoryResponseDTO responseDTO = new SocialHistoryResponseDTO();

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(socialHistoryRepository.findByPatient_IdAndActiveTrue(patientId)).thenReturn(List.of());
        when(socialHistoryRepository.countByPatient_Id(patientId)).thenReturn(0L);
        when(socialHistoryMapper.toEntity(any(), eq(patient), eq(hospital), eq(staff))).thenReturn(entity);
        when(socialHistoryRepository.save(entity)).thenReturn(entity);
        when(socialHistoryMapper.toResponseDTO(entity)).thenReturn(responseDTO);

        SocialHistoryResponseDTO result = service.createSocialHistory(dto);

        assertThat(result).isEqualTo(responseDTO);
        verify(socialHistoryRepository).save(entity);
    }

    @Test
    void createSocialHistory_patientNotFound_throws() {
        SocialHistoryRequestDTO dto = new SocialHistoryRequestDTO();
        dto.setPatientId(patientId);
        when(patientRepository.findById(patientId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.createSocialHistory(dto))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getSocialHistoryById_found() {
        PatientSocialHistory entity = new PatientSocialHistory();
        entity.setId(historyId);
        SocialHistoryResponseDTO responseDTO = new SocialHistoryResponseDTO();

        when(socialHistoryRepository.findById(historyId)).thenReturn(Optional.of(entity));
        when(recordReadScope.admits(any(), any(), any())).thenReturn(true);
        when(socialHistoryMapper.toResponseDTO(entity)).thenReturn(responseDTO);

        assertThat(service.getSocialHistoryById(historyId)).isEqualTo(responseDTO);
    }

    /** A version the caller's hospital may not read answers exactly as an id nobody holds. */
    @Test
    void getSocialHistoryById_answersAsUnknownWhenTheHospitalMayNotReadIt() {
        PatientSocialHistory entity = new PatientSocialHistory();
        entity.setId(historyId);
        entity.setHospital(hospital);
        entity.setPatient(patient);
        when(socialHistoryRepository.findById(historyId)).thenReturn(Optional.of(entity));
        when(recordReadScope.admits(eq(hospitalId), eq(patientId), any())).thenReturn(false);

        assertThatThrownBy(() -> service.getSocialHistoryById(historyId))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(socialHistoryMapper, org.mockito.Mockito.never()).toResponseDTO(any());
    }

    /** At a hospital, the list holds that hospital's versions and the ones the sharing rule opens. */
    @Test
    void getSocialHistoriesByPatientId_keepsToTheHospitalsTheCallerMayRead() {
        UUID elsewhereId = UUID.randomUUID();
        Hospital elsewhere = new Hospital();
        elsewhere.setId(elsewhereId);
        PatientSocialHistory here = new PatientSocialHistory();
        here.setId(UUID.randomUUID());
        here.setHospital(hospital);
        PatientSocialHistory there = new PatientSocialHistory();
        there.setId(UUID.randomUUID());
        there.setHospital(elsewhere);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(socialHistoryRepository.findByPatient_IdOrderByRecordedDateDesc(patientId)).thenReturn(List.of(here, there));
        when(recordReadScope.readableHospitalIds(patientId, hospitalId)).thenReturn(java.util.Set.of(hospitalId));
        SocialHistoryResponseDTO dto = new SocialHistoryResponseDTO();
        when(socialHistoryMapper.toResponseDTO(here)).thenReturn(dto);

        assertThat(service.getSocialHistoriesByPatientId(patientId)).containsExactly(dto);
        verify(socialHistoryMapper, org.mockito.Mockito.never()).toResponseDTO(there);
        verify(recordReadScope).recordReach(eq(patientId), eq(hospitalId), eq(List.of(hospitalId)), any());
    }

    /** The current version another hospital recorded is not shown where that hospital's rows are not read. */
    @Test
    void getCurrentSocialHistory_isNoneWhenItsHospitalMayNotBeRead() {
        Hospital elsewhere = new Hospital();
        elsewhere.setId(UUID.randomUUID());
        PatientSocialHistory there = new PatientSocialHistory();
        there.setHospital(elsewhere);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(socialHistoryRepository.findFirstByPatient_IdAndActiveTrueOrderByRecordedDateDesc(patientId))
                .thenReturn(Optional.of(there));
        when(recordReadScope.readableHospitalIds(patientId, hospitalId)).thenReturn(java.util.Set.of(hospitalId));

        assertThat(service.getCurrentSocialHistory(patientId)).isNull();
        verify(socialHistoryMapper, org.mockito.Mockito.never()).toResponseDTO(any());
    }

    @Test
    void getSocialHistoryById_notFound_throws() {
        when(socialHistoryRepository.findById(historyId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getSocialHistoryById(historyId))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getSocialHistoriesByPatientId_patientNotFound_throws() {
        // The read now authorizes through PatientChartAccess (unscoped lookup +
        // registration check) instead of the tenant-scoped existsById, which
        // filtered on Patient.hospitalId — the patient's FIRST hospital.
        when(patientChartAccess.require(eq(patientId), any()))
            .thenThrow(new ResourceNotFoundException("patient.notFound", patientId));

        assertThatThrownBy(() -> service.getSocialHistoriesByPatientId(patientId))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getSocialHistoriesByPatientId_returnsList() {
        when(patientChartAccess.require(eq(patientId), any())).thenReturn(patient);
        PatientSocialHistory entity = new PatientSocialHistory();
        when(socialHistoryRepository.findByPatient_IdOrderByRecordedDateDesc(patientId)).thenReturn(List.of(entity));
        SocialHistoryResponseDTO dto = new SocialHistoryResponseDTO();
        when(socialHistoryMapper.toResponseDTO(entity)).thenReturn(dto);

        List<SocialHistoryResponseDTO> result = service.getSocialHistoriesByPatientId(patientId);

        assertThat(result).hasSize(1);
    }

    @Test
    void getCurrentSocialHistory_patientNotFound_throws() {
        // The read now authorizes through PatientChartAccess (unscoped lookup +
        // registration check) instead of the tenant-scoped existsById, which
        // filtered on Patient.hospitalId — the patient's FIRST hospital.
        when(patientChartAccess.require(eq(patientId), any()))
            .thenThrow(new ResourceNotFoundException("patient.notFound", patientId));

        assertThatThrownBy(() -> service.getCurrentSocialHistory(patientId))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getCurrentSocialHistory_noCurrent_returnsNull() {
        when(patientChartAccess.require(eq(patientId), any())).thenReturn(patient);
        when(socialHistoryRepository.findFirstByPatient_IdAndActiveTrueOrderByRecordedDateDesc(patientId))
                .thenReturn(Optional.empty());

        assertThat(service.getCurrentSocialHistory(patientId)).isNull();
    }

    @Test
    void updateSocialHistory_notFound_throws() {
        SocialHistoryRequestDTO dto = new SocialHistoryRequestDTO();
        when(socialHistoryRepository.findById(historyId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateSocialHistory(historyId, dto))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void updateSocialHistory_success() {
        SocialHistoryRequestDTO dto = new SocialHistoryRequestDTO();
        dto.setAlcoholUse(false); // QA D1148: a version carries at least one answer
        PatientSocialHistory existing = new PatientSocialHistory();
        existing.setId(historyId);
        SocialHistoryResponseDTO responseDTO = new SocialHistoryResponseDTO();

        when(socialHistoryRepository.findById(historyId)).thenReturn(Optional.of(existing));
        when(socialHistoryRepository.save(existing)).thenReturn(existing);
        when(socialHistoryMapper.toResponseDTO(existing)).thenReturn(responseDTO);

        SocialHistoryResponseDTO result = service.updateSocialHistory(historyId, dto);

        assertThat(result).isEqualTo(responseDTO);
        verify(socialHistoryMapper).updateEntity(existing, dto);
    }

    @Test
    void deleteSocialHistory_softDeletes() {
        PatientSocialHistory entity = new PatientSocialHistory();
        entity.setId(historyId);
        entity.setActive(true);

        when(socialHistoryRepository.findById(historyId)).thenReturn(Optional.of(entity));
        when(socialHistoryRepository.save(entity)).thenReturn(entity);

        service.deleteSocialHistory(historyId);

        assertThat(entity.getActive()).isFalse();
        verify(socialHistoryRepository).save(entity);
    }

    @Test
    void deleteSocialHistory_notFound_throws() {
        when(socialHistoryRepository.findById(historyId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deleteSocialHistory(historyId))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void createSocialHistory_deactivatesPreviousRecords() {
        SocialHistoryRequestDTO dto = new SocialHistoryRequestDTO();
        dto.setPatientId(patientId);
        dto.setHospitalId(hospitalId);
        dto.setActive(true);
        dto.setTobaccoUse(false); // QA D1148: a version carries at least one answer

        PatientSocialHistory previousHistory = new PatientSocialHistory();
        previousHistory.setActive(true);
        PatientSocialHistory newEntity = new PatientSocialHistory();
        newEntity.setId(historyId);

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(socialHistoryRepository.findByPatient_IdAndActiveTrue(patientId)).thenReturn(List.of(previousHistory));
        when(socialHistoryRepository.countByPatient_Id(patientId)).thenReturn(1L);
        when(socialHistoryMapper.toEntity(any(), eq(patient), eq(hospital), isNull())).thenReturn(newEntity);
        when(socialHistoryRepository.save(any())).thenReturn(newEntity);
        when(socialHistoryMapper.toResponseDTO(newEntity)).thenReturn(new SocialHistoryResponseDTO());

        service.createSocialHistory(dto);

        assertThat(previousHistory.getActive()).isFalse();
    }
}
