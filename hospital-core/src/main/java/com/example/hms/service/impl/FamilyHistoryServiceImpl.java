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
import com.example.hms.service.FamilyHistoryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
@Transactional
public class FamilyHistoryServiceImpl implements FamilyHistoryService {
    private static final String FAMILY_HISTORY_NOT_FOUND_KEY = "familyHistory.notFound";



    private final FamilyHistoryRepository familyHistoryRepository;
    private final PatientRepository patientRepository;
    private final com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;
    private final HospitalRepository hospitalRepository;
    private final StaffRepository staffRepository;
    private final FamilyHistoryMapper familyHistoryMapper;
    private final com.example.hms.service.recordaccess.RecordAccessPolicy recordAccessPolicy;
    private final com.example.hms.service.recordaccess.CrossHospitalReachRecorder reachRecorder;
    /** The hospital check of the read by id: the rule the patient's lists follow. */
    private final com.example.hms.service.support.RecordReadScope recordReadScope;

    @Override
    public FamilyHistoryResponseDTO createFamilyHistory(FamilyHistoryRequestDTO requestDTO) {
        log.info("Creating family history for patient: {}", requestDTO.getPatientId());

        Patient patient = patientRepository.findById(requestDTO.getPatientId())
                .orElseThrow(() -> new ResourceNotFoundException("patient.notFound", requestDTO.getPatientId()));

        Hospital hospital = hospitalRepository.findClinicalById(requestDTO.getHospitalId())
                .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", requestDTO.getHospitalId()));
        // QA r5 tenancy sweep: the row is written at the caller's acting hospital; the body's id is a claim.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(hospital, "hospital.notFound", requestDTO.getHospitalId());
        // QA D401: the patient must be registered at the hospital the row is written in.
        patientRegistrationGuard.requireRegisteredAt(patient.getId(), hospital.getId());

        // QA D503 class: the recorder is the caller, not a colleague named in the body.
        Staff recordedBy = com.example.hms.security.CallerIdentity.resolveActor(staffRepository, requestDTO.getRecordedByStaffId(), hospital.getId());

        PatientFamilyHistory familyHistory = familyHistoryMapper.toEntity(requestDTO, patient, hospital, recordedBy);
        PatientFamilyHistory savedHistory = familyHistoryRepository.save(familyHistory);

        log.info("Family history created with id: {}", savedHistory.getId());
        return familyHistoryMapper.toResponseDTO(savedHistory);
    }

    @Override
    @Transactional(readOnly = true)
    public FamilyHistoryResponseDTO getFamilyHistoryById(UUID id) {
        log.debug("Fetching family history with id: {}", id);
        
        PatientFamilyHistory familyHistory = familyHistoryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(FAMILY_HISTORY_NOT_FOUND_KEY, id));
        // Read by id as the patient's lists read it: at the hospital that recorded it, or under the
        // sharing rule (accounted); any other caller gets the unknown id's answer.
        if (!recordReadScope.admits(
                com.example.hms.service.recordaccess.CrossHospitalReachRecorder.hospitalIdOf(familyHistory.getHospital()),
                familyHistory.getPatient() != null ? familyHistory.getPatient().getId() : null,
                "Cross-hospital family history read on the treatment relationship")) {
            throw new ResourceNotFoundException(FAMILY_HISTORY_NOT_FOUND_KEY, id);
        }

        return familyHistoryMapper.toResponseDTO(familyHistory);
    }

    @Override
    @Transactional(readOnly = true)
    public List<FamilyHistoryResponseDTO> getFamilyHistoriesByPatientId(UUID patientId) {
        log.debug("Fetching family histories for patient: {}", patientId);

        if (!patientRepository.existsById(patientId)) {
            throw new ResourceNotFoundException("patient.notFound", patientId);
        }

        List<PatientFamilyHistory> histories = sharedHere(patientId,
                familyHistoryRepository.findByPatient_IdOrderByRecordedDateDesc(patientId));
        
        return histories.stream()
                .map(familyHistoryMapper::toResponseDTO)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<FamilyHistoryResponseDTO> getGeneticConditions(UUID patientId) {
        log.debug("Fetching genetic conditions for patient: {}", patientId);

        if (!patientRepository.existsById(patientId)) {
            throw new ResourceNotFoundException("patient.notFound", patientId);
        }

        List<PatientFamilyHistory> geneticConditions = sharedHere(patientId,
                familyHistoryRepository.findByPatient_IdAndGeneticConditionTrueOrderByRecordedDateDesc(patientId));
        
        return geneticConditions.stream()
                .map(familyHistoryMapper::toResponseDTO)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<FamilyHistoryResponseDTO> getScreeningRecommendations(UUID patientId) {
        log.debug("Fetching screening recommendations for patient: {}", patientId);

        if (!patientRepository.existsById(patientId)) {
            throw new ResourceNotFoundException("patient.notFound", patientId);
        }

        List<PatientFamilyHistory> screeningNeeded = sharedHere(patientId,
                familyHistoryRepository.findByPatient_IdAndScreeningRecommendedTrueOrderByRecordedDateDesc(patientId));
        
        return screeningNeeded.stream()
                .map(familyHistoryMapper::toResponseDTO)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<FamilyHistoryResponseDTO> getFamilyHistoriesByConditionCategory(UUID patientId, String category) {
        log.debug("Fetching family histories by category {} for patient: {}", category, patientId);

        if (!patientRepository.existsById(patientId)) {
            throw new ResourceNotFoundException("patient.notFound", patientId);
        }

        List<PatientFamilyHistory> histories = sharedHere(patientId,
                familyHistoryRepository.findByPatient_IdAndConditionCategoryOrderByRecordedDateDesc(patientId, category));
        
        return histories.stream()
                .map(familyHistoryMapper::toResponseDTO)
                .toList();
    }

    /**
     * What a reader at the acting hospital may see of the patient's family history: the rows of
     * the hospitals the sharing rule opens ({@link com.example.hms.service.recordaccess.RecordAccessPolicy}),
     * every row of another hospital shown being accounted. A super-admin in global view and a
     * caller of several hospitals who selected none keep the rows as loaded.
     */
    private List<PatientFamilyHistory> sharedHere(UUID patientId, List<PatientFamilyHistory> rows) {
        // A request with no hospital to act at is refused here: only a super-admin in global view
        // and a patient reading their own record keep every row.
        UUID actingHospitalId =
            com.example.hms.security.tenant.TenantOwnership.actingHospitalIdOrNullForGlobalOrOwnPatient();
        if (actingHospitalId == null) {
            return rows;
        }
        UUID requesterUserId = com.example.hms.security.context.HospitalContextHolder.getContextOrEmpty()
            .getPrincipalUserId();
        java.util.Set<UUID> readable = recordAccessPolicy.readableHospitalIds(requesterUserId, patientId, actingHospitalId);
        List<PatientFamilyHistory> shown = rows.stream()
            .filter(row -> readable.contains(
                com.example.hms.service.recordaccess.CrossHospitalReachRecorder.hospitalIdOf(row.getHospital())))
            .toList();
        reachRecorder.recordReach(patientId, actingHospitalId, requesterUserId, null,
            com.example.hms.service.recordaccess.CrossHospitalReachRecorder.reachOf(shown.stream()
                .map(row -> com.example.hms.service.recordaccess.CrossHospitalReachRecorder.hospitalIdOf(row.getHospital()))
                .toList(), actingHospitalId),
            "Cross-hospital family history read on the treatment relationship");
        return shown;
    }

    @Override
    public FamilyHistoryResponseDTO updateFamilyHistory(UUID id, FamilyHistoryRequestDTO requestDTO) {
        log.info("Updating family history with id: {}", id);

        PatientFamilyHistory existingHistory = familyHistoryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(FAMILY_HISTORY_NOT_FOUND_KEY, id));
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(existingHistory.getHospital(), FAMILY_HISTORY_NOT_FOUND_KEY, id);

        // Update staff if changed
        if (requestDTO.getRecordedByStaffId() != null && 
            (existingHistory.getRecordedBy() == null || 
             !existingHistory.getRecordedBy().getId().equals(requestDTO.getRecordedByStaffId()))) {
            Staff recordedBy = com.example.hms.security.CallerIdentity.resolveActor(staffRepository, requestDTO.getRecordedByStaffId(),
                    com.example.hms.security.CallerIdentity.hospitalIdOf(existingHistory.getHospital()));
            existingHistory.setRecordedBy(recordedBy);
        }

        familyHistoryMapper.updateEntity(existingHistory, requestDTO);
        PatientFamilyHistory updatedHistory = familyHistoryRepository.save(existingHistory);

        log.info("Family history updated successfully: {}", id);
        return familyHistoryMapper.toResponseDTO(updatedHistory);
    }

    @Override
    public void deleteFamilyHistory(UUID id) {
        log.info("Deleting family history with id: {}", id);

        PatientFamilyHistory familyHistory = familyHistoryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(FAMILY_HISTORY_NOT_FOUND_KEY, id));
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(familyHistory.getHospital(), FAMILY_HISTORY_NOT_FOUND_KEY, id);

        // QA D1242 class (round 25): a removed entry stays removed; a repeat is refused.
        if (Boolean.FALSE.equals(familyHistory.getActive())) {
            throw new com.example.hms.exception.BusinessException("medicalHistory.r25.alreadyRemoved");
        }
        familyHistory.setActive(false);
        familyHistoryRepository.save(familyHistory);

        log.info("Family history soft deleted: {}", id);
    }
}
