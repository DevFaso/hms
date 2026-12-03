package com.example.hms.service;

import com.example.hms.mapper.HospitalMapper;
import com.example.hms.mapper.PatientConsentMapper;
import com.example.hms.mapper.PatientMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientConsent;
import com.example.hms.payload.dto.HospitalResponseDTO;
import com.example.hms.payload.dto.PatientConsentResponseDTO;
import com.example.hms.payload.dto.PatientResponseDTO;
import com.example.hms.repository.PatientConsentRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * E9 #65 — the service is read-only: two listings over the rows granted
 * before the consent-grant model was retired. The grant / revoke / active
 * cases went with the methods.
 */
@ExtendWith(MockitoExtension.class)
class PatientConsentServiceImplTest {

    @Mock private PatientConsentRepository consentRepository;
    @Mock private PatientConsentMapper consentMapper;
    @Mock private PatientMapper patientMapper;
    @Mock private HospitalMapper hospitalMapper;
    @Mock private com.example.hms.utility.RoleValidator roleValidator;

    @InjectMocks private PatientConsentServiceImpl service;

    private static PatientConsent consentFor(Patient patient) {
        Hospital fromHosp = Hospital.builder().build();
        fromHosp.setId(UUID.randomUUID());
        Hospital toHosp = Hospital.builder().build();
        toHosp.setId(UUID.randomUUID());
        PatientConsent consent = PatientConsent.builder()
            .patient(patient).fromHospital(fromHosp).toHospital(toHosp).build();
        consent.setId(UUID.randomUUID());
        return consent;
    }

    private void stubMappers(Patient patient) {
        when(patientMapper.toPatientDTOs(eq(List.of(patient)), any(UUID.class)))
            .thenReturn(List.of(new PatientResponseDTO()));
        when(hospitalMapper.toHospitalDTO(any(Hospital.class))).thenReturn(HospitalResponseDTO.builder().build());
        when(consentMapper.toDto(any(PatientConsent.class), any(), any(), any()))
            .thenReturn(PatientConsentResponseDTO.builder().build());
    }

    @Test
    void mixedHospitalPagesBatchEachHospitalAndKeepTheOriginalPageOrder() {
        // Only the authenticated super-admin global scope may include both hospitals.
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        PatientConsent first = consentFor(patient);
        PatientConsent otherHospital = consentFor(patient);
        PatientConsent last = consentFor(patient);
        last.setFromHospital(first.getFromHospital());
        Pageable pageable = PageRequest.of(2, 3);
        when(consentRepository.findAll(pageable)).thenReturn(new PageImpl<>(List.of(first, otherHospital, last), pageable, 9));
        PatientResponseDTO own = PatientResponseDTO.builder().id(patient.getId()).mrn("A-ONLY").build();
        PatientResponseDTO elsewhere = PatientResponseDTO.builder().id(patient.getId()).mrn("B-ONLY").build();
        when(patientMapper.toPatientDTOs(List.of(patient, patient), first.getFromHospital().getId()))
            .thenReturn(List.of(own, own));
        when(patientMapper.toPatientDTOs(List.of(patient), otherHospital.getFromHospital().getId()))
            .thenReturn(List.of(elsewhere));
        when(hospitalMapper.toHospitalDTO(any(Hospital.class))).thenReturn(HospitalResponseDTO.builder().build());
        when(consentMapper.toDto(any(PatientConsent.class), any(), any(), any())).thenAnswer(call ->
            PatientConsentResponseDTO.builder().id(((PatientConsent) call.getArgument(0)).getId())
                .patient(call.getArgument(1)).build());

        Page<PatientConsentResponseDTO> result = service.getAllConsents(pageable);

        assertThat(result.getContent()).extracting(PatientConsentResponseDTO::getId)
            .containsExactly(first.getId(), otherHospital.getId(), last.getId());
        assertThat(result.getContent()).extracting(row -> row.getPatient().getMrn())
            .containsExactly("A-ONLY", "B-ONLY", "A-ONLY");
        assertThat(result.getNumber()).isEqualTo(2);
        assertThat(result.getTotalElements()).isEqualTo(9);
        org.mockito.Mockito.verify(patientMapper, org.mockito.Mockito.times(2)).toPatientDTOs(any(), any());
        org.mockito.Mockito.verifyNoMoreInteractions(patientMapper);
    }

    @Test
    void getAllConsents_returnsPage() {
        Patient patient = Patient.builder().build();
        patient.setId(UUID.randomUUID());
        Page<PatientConsent> page = new PageImpl<>(List.of(consentFor(patient)));
        when(consentRepository.findAll(any(Pageable.class))).thenReturn(page);
        stubMappers(patient);

        Page<PatientConsentResponseDTO> result = service.getAllConsents(PageRequest.of(0, 10));

        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void getConsentsByPatient_returnsPage() {
        UUID patientId = UUID.randomUUID();
        Patient patient = Patient.builder().build();
        patient.setId(patientId);
        Page<PatientConsent> page = new PageImpl<>(List.of(consentFor(patient)));
        when(consentRepository.findAllByPatientId(eq(patientId), any(Pageable.class))).thenReturn(page);
        stubMappers(patient);

        Page<PatientConsentResponseDTO> result = service.getConsentsByPatient(patientId, PageRequest.of(0, 10));

        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void ownConsents_needNoHospitalScope_D4281() {
        UUID patientId = UUID.randomUUID();
        Patient patient = Patient.builder().build();
        patient.setId(patientId);
        when(consentRepository.findAllByPatientId(eq(patientId), any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of(consentFor(patient))));
        stubMappers(patient);

        Page<PatientConsentResponseDTO> result = service.getOwnConsents(patientId, PageRequest.of(0, 10));

        assertThat(result.getContent()).hasSize(1);
        org.mockito.Mockito.verifyNoInteractions(roleValidator);
        assertThat(service.getOwnConsents(null, PageRequest.of(0, 10)).getContent()).isEmpty();
    }

    @Test
    void getConsentsByPatient_empty_returnsEmptyPage() {
        UUID patientId = UUID.randomUUID();
        when(consentRepository.findAllByPatientId(eq(patientId), any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of()));

        Page<PatientConsentResponseDTO> result = service.getConsentsByPatient(patientId, PageRequest.of(0, 10));

        assertThat(result.getContent()).isEmpty();
    }

    @Test
    void hospitalCallerUsesTheScopedQueryBeforePaginationAndMapsOnlyInItsOwnScope() {
        UUID hospital = UUID.randomUUID();
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        PatientConsent row = consentFor(patient);
        row.getToHospital().setId(hospital);
        Pageable pageable = PageRequest.of(0, 1);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospital);
        when(consentRepository.findVisibleInHospital(hospital, null, pageable))
            .thenReturn(new PageImpl<>(List.of(row), pageable, 2));
        stubMappers(patient);
        Page<PatientConsentResponseDTO> result = service.getAllConsents(pageable);
        assertThat(result.getTotalElements()).isEqualTo(2);
        org.mockito.Mockito.verify(consentRepository, org.mockito.Mockito.never()).findAll(any(Pageable.class));
        org.mockito.Mockito.verify(patientMapper).toPatientDTOs(List.of(patient), hospital);
    }

    @Test
    void hospitalPatientLookupUsesTheSameScopedPaginationQuery() {
        UUID hospital = UUID.randomUUID();
        UUID patient = UUID.randomUUID();
        Pageable pageable = PageRequest.of(0, 1);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospital);
        when(consentRepository.findVisibleInHospital(hospital, patient, pageable)).thenReturn(Page.empty(pageable));
        assertThat(service.getConsentsByPatient(patient, pageable).getTotalElements()).isZero();
        org.mockito.Mockito.verify(consentRepository, org.mockito.Mockito.never()).findAllByPatientId(any(), any());
    }
    @Test
    void missingOrRefusedHospitalContextCannotReachAnUnscopedRepositoryRead() {
        when(roleValidator.requireActiveHospitalId()).thenThrow(new com.example.hms.exception.BusinessException("request.hospitalContext.required"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.getAllConsents(PageRequest.of(0, 10)))
            .isInstanceOf(com.example.hms.exception.BusinessException.class);
        org.mockito.Mockito.verifyNoInteractions(consentRepository, patientMapper);
    }
}
