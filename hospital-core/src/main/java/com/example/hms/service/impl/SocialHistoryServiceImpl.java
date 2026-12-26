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
import com.example.hms.service.SocialHistoryService;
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
public class SocialHistoryServiceImpl implements SocialHistoryService {
    /** QA D401: a patient write lands only at a hospital the patient is registered at. */
    private final com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;

    private static final String SOCIAL_HISTORY_NOT_FOUND_KEY = "socialHistory.notFound";



    private final SocialHistoryRepository socialHistoryRepository;
    private final PatientRepository patientRepository;
    private final PatientChartAccess patientChartAccess;
    private final RoleValidator roleValidator;
    private final HospitalRepository hospitalRepository;
    private final StaffRepository staffRepository;
    private final SocialHistoryMapper socialHistoryMapper;
    /** The hospital check of the reads: a version another hospital recorded opens only under the sharing rule. */
    private final com.example.hms.service.support.RecordReadScope recordReadScope;

    private static final String REACH_DESCRIPTION = "Cross-hospital social history read on the treatment relationship";

    /** The fields of a version that are not answers: who, where, when, and the version flags. */
    static final java.util.Set<String> SOCIAL_HISTORY_METADATA = java.util.Set.of(
        "patientId", "hospitalId", "recordedByStaffId", "recordedDate", "versionNumber", "active");

    @Override
    public SocialHistoryResponseDTO createSocialHistory(SocialHistoryRequestDTO requestDTO) {
        log.info("Creating social history for patient: {}", requestDTO.getPatientId());

        Patient patient = patientRepository.findById(requestDTO.getPatientId())
                .orElseThrow(() -> new ResourceNotFoundException("patient.notFound", requestDTO.getPatientId()));

        Hospital hospital = hospitalRepository.findClinicalById(requestDTO.getHospitalId())
                .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", requestDTO.getHospitalId()));
        // QA r5 tenancy sweep: the row is written at the caller's acting hospital; the body's id is a claim.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(hospital, "hospital.notFound", requestDTO.getHospitalId());
        patientRegistrationGuard.requireRegisteredAt(patient.getId(), hospital.getId());
        // QA D1148 (round 21): a new version says something; an empty one was
        // stored and superseded the patient's real history.
        com.example.hms.service.support.ClinicalContent.requireAnyAnswer(requestDTO, SOCIAL_HISTORY_METADATA,
            "additionalNotes", "socialHistory.contentRequired");

        // QA D503 class: the recorder is the caller, not a colleague named in the body.
        Staff recordedBy = com.example.hms.security.CallerIdentity.resolveActor(staffRepository, requestDTO.getRecordedByStaffId(), hospital.getId());

        // If this is a new active record, deactivate previous ones
        if (requestDTO.getActive() == null || Boolean.TRUE.equals(requestDTO.getActive())) {
            socialHistoryRepository.findByPatient_IdAndActiveTrue(patient.getId())
                    .forEach(history -> {
                        history.setActive(false);
                        socialHistoryRepository.save(history);
                    });
        }

        // Determine version number
        long count = socialHistoryRepository.countByPatient_Id(patient.getId());
        if (requestDTO.getVersionNumber() == null) {
            requestDTO.setVersionNumber((int) (count + 1));
        }

        PatientSocialHistory socialHistory = socialHistoryMapper.toEntity(requestDTO, patient, hospital, recordedBy);
        PatientSocialHistory savedHistory = socialHistoryRepository.save(socialHistory);

        log.info("Social history created with id: {}", savedHistory.getId());
        return socialHistoryMapper.toResponseDTO(savedHistory);
    }

    @Override
    @Transactional(readOnly = true)
    public SocialHistoryResponseDTO getSocialHistoryById(UUID id) {
        log.debug("Fetching social history with id: {}", id);
        
        PatientSocialHistory socialHistory = socialHistoryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(SOCIAL_HISTORY_NOT_FOUND_KEY, id));
        if (!recordReadScope.admits(hospitalIdOf(socialHistory), patientIdOf(socialHistory), REACH_DESCRIPTION)) {
            throw new ResourceNotFoundException(SOCIAL_HISTORY_NOT_FOUND_KEY, id);
        }

        return socialHistoryMapper.toResponseDTO(socialHistory);
    }

    @Override
    @Transactional(readOnly = true)
    public List<SocialHistoryResponseDTO> getSocialHistoriesByPatientId(UUID patientId) {
        log.debug("Fetching social histories for patient: {}", patientId);

        // existsById is the TENANT-SCOPED finder: it filters on Patient.hospitalId,
        // the patient's FIRST hospital. A patient registered at A and later at B
        // therefore 404'd here for every caller at B, while the chart header beside
        // this tab loaded fine — that endpoint resolves unscoped and checks the
        // registration table. PatientChartAccess is that rule, extracted, so the
        // tab and the header can no longer disagree.
        UUID actingHospitalId = roleValidator.requireActiveHospitalId();
        patientChartAccess.require(patientId, actingHospitalId);

        List<PatientSocialHistory> histories = sharedHere(patientId, actingHospitalId,
            socialHistoryRepository.findByPatient_IdOrderByRecordedDateDesc(patientId));
        
        return histories.stream()
                .map(socialHistoryMapper::toResponseDTO)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public SocialHistoryResponseDTO getCurrentSocialHistory(UUID patientId) {
        log.debug("Fetching current social history for patient: {}", patientId);

        // existsById is the TENANT-SCOPED finder: it filters on Patient.hospitalId,
        // the patient's FIRST hospital. A patient registered at A and later at B
        // therefore 404'd here for every caller at B, while the chart header beside
        // this tab loaded fine — that endpoint resolves unscoped and checks the
        // registration table. PatientChartAccess is that rule, extracted, so the
        // tab and the header can no longer disagree.
        UUID actingHospitalId = roleValidator.requireActiveHospitalId();
        patientChartAccess.require(patientId, actingHospitalId);

        // One version is current for the patient, wherever it was recorded: when the caller may not
        // read that hospital's rows there is none to show, never an older version presented as current.
        PatientSocialHistory current = sharedHere(patientId, actingHospitalId, socialHistoryRepository
                .findFirstByPatient_IdAndActiveTrueOrderByRecordedDateDesc(patientId).stream().toList())
                .stream().findFirst().orElse(null);

        return current != null ? socialHistoryMapper.toResponseDTO(current) : null;
    }

    /**
     * The rows the caller reads at {@code actingHospitalId}: that hospital's, and the others the sharing rule
     * opens (accounted). A verified super-admin in global view ({@code null}) reads them all.
     */
    private List<PatientSocialHistory> sharedHere(UUID patientId, UUID actingHospitalId,
                                                  List<PatientSocialHistory> rows) {
        if (actingHospitalId == null) {
            return rows;
        }
        java.util.Set<UUID> readable = recordReadScope.readableHospitalIds(patientId, actingHospitalId);
        List<PatientSocialHistory> shown = rows.stream()
            .filter(row -> readable.contains(hospitalIdOf(row)))
            .toList();
        recordReadScope.recordReach(patientId, actingHospitalId,
            shown.stream().map(SocialHistoryServiceImpl::hospitalIdOf).toList(), REACH_DESCRIPTION);
        return shown;
    }

    private static UUID hospitalIdOf(PatientSocialHistory row) {
        return row.getHospital() != null ? row.getHospital().getId() : null;
    }

    private static UUID patientIdOf(PatientSocialHistory row) {
        return row.getPatient() != null ? row.getPatient().getId() : null;
    }

    @Override
    public SocialHistoryResponseDTO updateSocialHistory(UUID id, SocialHistoryRequestDTO requestDTO) {
        log.info("Updating social history with id: {}", id);

        PatientSocialHistory existingHistory = socialHistoryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(SOCIAL_HISTORY_NOT_FOUND_KEY, id));
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(existingHistory.getHospital(), SOCIAL_HISTORY_NOT_FOUND_KEY, id);
        // QA D1148: an edit leaves something in the version.
        com.example.hms.service.support.ClinicalContent.requireAnyAnswer(requestDTO, SOCIAL_HISTORY_METADATA,
            "additionalNotes", "socialHistory.contentRequired");

        // Update staff if changed
        if (requestDTO.getRecordedByStaffId() != null && 
            (existingHistory.getRecordedBy() == null || 
             !existingHistory.getRecordedBy().getId().equals(requestDTO.getRecordedByStaffId()))) {
            Staff recordedBy = com.example.hms.security.CallerIdentity.resolveActor(staffRepository, requestDTO.getRecordedByStaffId(),
                    com.example.hms.security.CallerIdentity.hospitalIdOf(existingHistory.getHospital()));
            existingHistory.setRecordedBy(recordedBy);
        }

        socialHistoryMapper.updateEntity(existingHistory, requestDTO);
        PatientSocialHistory updatedHistory = socialHistoryRepository.save(existingHistory);

        log.info("Social history updated successfully: {}", id);
        return socialHistoryMapper.toResponseDTO(updatedHistory);
    }

    @Override
    public void deleteSocialHistory(UUID id) {
        log.info("Deleting social history with id: {}", id);

        PatientSocialHistory socialHistory = socialHistoryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(SOCIAL_HISTORY_NOT_FOUND_KEY, id));
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(socialHistory.getHospital(), SOCIAL_HISTORY_NOT_FOUND_KEY, id);

        // QA D1242 class (round 25): a removed entry stays removed; a repeat is refused.
        if (Boolean.FALSE.equals(socialHistory.getActive())) {
            throw new com.example.hms.exception.BusinessException("medicalHistory.r25.alreadyRemoved");
        }
        socialHistory.setActive(false);
        socialHistoryRepository.save(socialHistory);

        log.info("Social history soft deleted: {}", id);
    }
}
