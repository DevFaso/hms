package com.example.hms.service.impl;

import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.FamilyHistoryMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientFamilyHistory;
import com.example.hms.model.Staff;
import com.example.hms.payload.dto.medicalhistory.FamilyHistoryRequestDTO;
import com.example.hms.payload.dto.medicalhistory.FamilyHistoryResponseDTO;
import com.example.hms.repository.FamilyHistoryRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FamilyHistoryServiceImplTest {

    @Mock
    private com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;

    @Mock private FamilyHistoryRepository familyHistoryRepository;
    @Mock private PatientRepository patientRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private StaffRepository staffRepository;
    @Mock private FamilyHistoryMapper familyHistoryMapper;
    @Mock private com.example.hms.service.recordaccess.RecordAccessPolicy recordAccessPolicy;
    @Mock private com.example.hms.service.recordaccess.CrossHospitalReachRecorder reachRecorder;
    @Mock private com.example.hms.service.support.RecordReadScope recordReadScope;

    @InjectMocks
    private FamilyHistoryServiceImpl service;

    private UUID patientId, hospitalId, staffId, historyId;
    private Patient patient;
    private Hospital hospital;
    private Staff staff;

    @BeforeEach
    void setUp() {
        patientId = UUID.randomUUID();
        hospitalId = UUID.randomUUID();
        staffId = UUID.randomUUID();
        historyId = UUID.randomUUID();
        patient = new Patient(); patient.setId(patientId);
        hospital = Hospital.builder().build(); hospital.setId(hospitalId);
        staff = new Staff(); staff.setId(staffId);
        com.example.hms.security.CallerIdentityTestSupport.actAs(staff, hospital);
    }

    @org.junit.jupiter.api.AfterEach
    void clearCallerIdentity() {
        com.example.hms.security.CallerIdentityTestSupport.clear();
        com.example.hms.security.context.HospitalContextHolder.clear();
    }

    @Test
    void createFamilyHistory_success() {
        FamilyHistoryRequestDTO dto = new FamilyHistoryRequestDTO();
        dto.setPatientId(patientId);
        dto.setHospitalId(hospitalId);
        dto.setRecordedByStaffId(staffId);

        PatientFamilyHistory entity = new PatientFamilyHistory();
        entity.setId(historyId);
        FamilyHistoryResponseDTO response = new FamilyHistoryResponseDTO();

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(familyHistoryMapper.toEntity(any(), eq(patient), eq(hospital), eq(staff))).thenReturn(entity);
        when(familyHistoryRepository.save(entity)).thenReturn(entity);
        when(familyHistoryMapper.toResponseDTO(entity)).thenReturn(response);

        assertThat(service.createFamilyHistory(dto)).isEqualTo(response);
    }

    @Test
    void createFamilyHistory_patientNotFound() {
        FamilyHistoryRequestDTO dto = new FamilyHistoryRequestDTO();
        dto.setPatientId(patientId);
        when(patientRepository.findById(patientId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.createFamilyHistory(dto)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getFamilyHistoryById_found() {
        PatientFamilyHistory entity = new PatientFamilyHistory();
        FamilyHistoryResponseDTO response = new FamilyHistoryResponseDTO();
        when(familyHistoryRepository.findById(historyId)).thenReturn(Optional.of(entity));
        when(recordReadScope.admits(any(), any(), any())).thenReturn(true);
        when(familyHistoryMapper.toResponseDTO(entity)).thenReturn(response);
        assertThat(service.getFamilyHistoryById(historyId)).isEqualTo(response);
    }

    /** An entry the caller may not read at the acting hospital answers as an unknown id. */
    @Test
    void getFamilyHistoryById_notReadableHere_answersAsUnknown() {
        PatientFamilyHistory entity = new PatientFamilyHistory();
        when(familyHistoryRepository.findById(historyId)).thenReturn(Optional.of(entity));
        when(recordReadScope.admits(any(), any(), any())).thenReturn(false);
        assertThatThrownBy(() -> service.getFamilyHistoryById(historyId)).isInstanceOf(ResourceNotFoundException.class);
        verify(familyHistoryMapper, never()).toResponseDTO(any());
    }

    @Test
    void getFamilyHistoryById_notFound() {
        when(familyHistoryRepository.findById(historyId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getFamilyHistoryById(historyId)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getFamilyHistoriesByPatientId_success() {
        when(patientRepository.existsById(patientId)).thenReturn(true);
        when(familyHistoryRepository.findByPatient_IdOrderByRecordedDateDesc(patientId)).thenReturn(List.of(new PatientFamilyHistory()));
        when(familyHistoryMapper.toResponseDTO(any())).thenReturn(new FamilyHistoryResponseDTO());
        assertThat(service.getFamilyHistoriesByPatientId(patientId)).hasSize(1);
    }

    @Test
    void getFamilyHistoriesByPatientId_patientNotFound() {
        when(patientRepository.existsById(patientId)).thenReturn(false);
        assertThatThrownBy(() -> service.getFamilyHistoriesByPatientId(patientId)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getGeneticConditions_success() {
        when(patientRepository.existsById(patientId)).thenReturn(true);
        when(familyHistoryRepository.findByPatient_IdAndGeneticConditionTrueOrderByRecordedDateDesc(patientId)).thenReturn(List.of());
        assertThat(service.getGeneticConditions(patientId)).isEmpty();
    }

    @Test
    void getGeneticConditions_patientNotFound() {
        when(patientRepository.existsById(patientId)).thenReturn(false);
        assertThatThrownBy(() -> service.getGeneticConditions(patientId)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getScreeningRecommendations_success() {
        when(patientRepository.existsById(patientId)).thenReturn(true);
        when(familyHistoryRepository.findByPatient_IdAndScreeningRecommendedTrueOrderByRecordedDateDesc(patientId)).thenReturn(List.of());
        assertThat(service.getScreeningRecommendations(patientId)).isEmpty();
    }

    @Test
    void getScreeningRecommendations_patientNotFound() {
        when(patientRepository.existsById(patientId)).thenReturn(false);
        assertThatThrownBy(() -> service.getScreeningRecommendations(patientId)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getFamilyHistoriesByConditionCategory_success() {
        when(patientRepository.existsById(patientId)).thenReturn(true);
        when(familyHistoryRepository.findByPatient_IdAndConditionCategoryOrderByRecordedDateDesc(patientId, "CARDIAC")).thenReturn(List.of());
        assertThat(service.getFamilyHistoriesByConditionCategory(patientId, "CARDIAC")).isEmpty();
    }

    @Test
    void updateFamilyHistory_success() {
        PatientFamilyHistory existing = new PatientFamilyHistory();
        existing.setId(historyId);
        FamilyHistoryRequestDTO dto = new FamilyHistoryRequestDTO();
        FamilyHistoryResponseDTO response = new FamilyHistoryResponseDTO();

        when(familyHistoryRepository.findById(historyId)).thenReturn(Optional.of(existing));
        when(familyHistoryRepository.save(existing)).thenReturn(existing);
        when(familyHistoryMapper.toResponseDTO(existing)).thenReturn(response);

        assertThat(service.updateFamilyHistory(historyId, dto)).isEqualTo(response);
        verify(familyHistoryMapper).updateEntity(existing, dto);
    }

    @Test
    void updateFamilyHistory_notFound() {
        when(familyHistoryRepository.findById(historyId)).thenReturn(Optional.empty());
        FamilyHistoryRequestDTO request = new FamilyHistoryRequestDTO();
        assertThatThrownBy(() -> service.updateFamilyHistory(historyId, request))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void deleteFamilyHistory_softDeletes() {
        PatientFamilyHistory entity = new PatientFamilyHistory();
        entity.setId(historyId);
        entity.setActive(true);
        when(familyHistoryRepository.findById(historyId)).thenReturn(Optional.of(entity));
        when(familyHistoryRepository.save(entity)).thenReturn(entity);

        service.deleteFamilyHistory(historyId);

        assertThat(entity.getActive()).isFalse();
    }

    @Test
    void deleteFamilyHistory_notFound() {
        when(familyHistoryRepository.findById(historyId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.deleteFamilyHistory(historyId)).isInstanceOf(ResourceNotFoundException.class);
    }

    // ── QA r5 tenancy sweep: the D262 shape on a history row ──

    @Test
    void deleteFamilyHistory_ofAnotherHospital_isNotFoundAndKept() {
        PatientFamilyHistory entity = new PatientFamilyHistory();
        entity.setId(historyId);
        entity.setActive(true);
        entity.setHospital(hospital);
        when(familyHistoryRepository.findById(historyId)).thenReturn(Optional.of(entity));
        UUID hospitalB = UUID.randomUUID();
        com.example.hms.security.context.HospitalContextHolder.setContext(
            com.example.hms.security.context.HospitalContext.builder()
                .activeHospitalId(hospitalB).permittedHospitalIds(java.util.Set.of(hospitalB)).build());
        try {
            assertThatThrownBy(() -> service.deleteFamilyHistory(historyId)).isInstanceOf(ResourceNotFoundException.class);
            assertThat(entity.getActive()).isTrue();
            verify(familyHistoryRepository, never()).save(any());
        } finally {
            com.example.hms.security.context.HospitalContextHolder.clear();
        }
    }

    @Test
    void aReaderActingAtAHospitalSeesOnlyTheRowsTheSharingRuleOpens() {
        // The reader works at both hospitals and acts at the second; the first one's row is not shared.
        UUID reader = UUID.randomUUID();
        UUID actingHospitalId = UUID.randomUUID();
        Hospital acting = new Hospital(); acting.setId(actingHospitalId);
        PatientFamilyHistory elsewhere = new PatientFamilyHistory(); elsewhere.setHospital(hospital);
        elsewhere.setId(UUID.randomUUID());
        PatientFamilyHistory here = new PatientFamilyHistory(); here.setHospital(acting);
        here.setId(UUID.randomUUID());
        com.example.hms.security.context.HospitalContextHolder.setContext(
            com.example.hms.security.context.HospitalContext.builder()
                .principalUserId(reader)
                .permittedHospitalIds(java.util.Set.of(hospitalId, actingHospitalId))
                .activeHospitalId(actingHospitalId)
                .headerOverridden(true)
                .build());
        when(patientRepository.existsById(patientId)).thenReturn(true);
        when(recordAccessPolicy.readableHospitalIds(reader, patientId, actingHospitalId))
            .thenReturn(java.util.Set.of(actingHospitalId));
        when(familyHistoryRepository.findByPatient_IdOrderByRecordedDateDesc(patientId)).thenReturn(List.of(elsewhere, here));
        when(familyHistoryRepository.findByPatient_IdAndGeneticConditionTrueOrderByRecordedDateDesc(patientId))
            .thenReturn(List.of(elsewhere));
        when(familyHistoryRepository.findByPatient_IdAndScreeningRecommendedTrueOrderByRecordedDateDesc(patientId))
            .thenReturn(List.of(elsewhere));
        when(familyHistoryRepository.findByPatient_IdAndConditionCategoryOrderByRecordedDateDesc(patientId, "CANCER"))
            .thenReturn(List.of(elsewhere));
        when(familyHistoryMapper.toResponseDTO(any())).thenReturn(new FamilyHistoryResponseDTO());

        assertThat(service.getFamilyHistoriesByPatientId(patientId)).hasSize(1);
        assertThat(service.getGeneticConditions(patientId)).isEmpty();
        assertThat(service.getScreeningRecommendations(patientId)).isEmpty();
        assertThat(service.getFamilyHistoriesByConditionCategory(patientId, "CANCER")).isEmpty();
        verify(familyHistoryMapper).toResponseDTO(here);
        verify(familyHistoryMapper, never()).toResponseDTO(elsewhere);

        // Shared by the policy: the other hospital's row is shown as well.
        when(recordAccessPolicy.readableHospitalIds(reader, patientId, actingHospitalId))
            .thenReturn(java.util.Set.of(actingHospitalId, hospitalId));
        assertThat(service.getFamilyHistoriesByPatientId(patientId)).hasSize(2);
    }
}
