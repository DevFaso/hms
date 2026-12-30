package com.example.hms.service.impl;

import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.IsolationMapper;
import com.example.hms.model.Admission;
import com.example.hms.model.Hospital;
import com.example.hms.model.IsolationPrecaution;
import com.example.hms.model.Patient;
import com.example.hms.payload.dto.isolation.DiscontinuePrecautionRequestDTO;
import com.example.hms.payload.dto.isolation.IsolationPrecautionRequestDTO;
import com.example.hms.payload.dto.isolation.IsolationPrecautionResponseDTO;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.IsolationPrecautionRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.IsolationService;
import com.example.hms.service.support.PatientChartAccess;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Isolation precautions (Tier 2 item 32).
 *
 * <p>See {@link IsolationService}. Tenancy follows the house 404-not-403
 * idiom: a precaution belonging to another hospital is indistinguishable
 * from one that does not exist.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class IsolationServiceImpl implements IsolationService {

    private static final String MSG_NOT_FOUND = "isolation.precaution.notFound";

    private final Clock clock;
    private final IsolationPrecautionRepository precautionRepository;
    private final AdmissionRepository admissionRepository;
    private final HospitalRepository hospitalRepository;
    private final StaffRepository staffRepository;
    private final PatientChartAccess patientChartAccess;
    private final IsolationMapper mapper;
    private final RoleValidator roleValidator;
    private final com.example.hms.service.support.DischargedPatientGuard dischargedPatientGuard;

    @Override
    public IsolationPrecautionResponseDTO startPrecaution(IsolationPrecautionRequestDTO request) {
        UUID hospitalId = requireHospital();
        Patient patient = patientChartAccess.require(request.getPatientId(), hospitalId);

        if (!StringUtils.hasText(request.getReason())) {
            throw new com.example.hms.exception.FieldBusinessException("reason", "isolation.precaution.reasonRequired");
        }
        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(patient);
        // QA D1477: a precaution is for a patient under care here. Lifting one stays open.
        dischargedPatientGuard.requireNotDischargedWithoutVisit(patient.getId(), hospitalId,
            "isolation.precaution.patientDischarged");
        precautionRepository.findActiveOfType(patient.getId(), request.getPrecautionType())
            .ifPresent(existing -> {
                throw new com.example.hms.exception.FieldBusinessException("precautionType", "isolation.precaution.alreadyActive",
                    com.example.hms.utility.MessageUtil.resolve("isolation.type." + request.getPrecautionType().name()));
            });

        IsolationPrecaution precaution = IsolationPrecaution.builder()
            .hospital(hospitalRef(hospitalId))
            .patient(patient)
            .admission(resolveAdmission(request.getAdmissionId(), patient.getId(), hospitalId))
            .precautionType(request.getPrecautionType())
            .reason(request.getReason())
            .suspectedOrganism(request.getSuspectedOrganism())
            .startedAt(LocalDateTime.now(clock))
            .orderedBy(com.example.hms.security.CallerIdentity.resolveActor(staffRepository, request.getOrderedByStaffId(), hospitalId))
            .notes(request.getNotes())
            .build();

        IsolationPrecaution saved = precautionRepository.save(precaution);

        // Loud on purpose: an airborne precaution changes where the patient may
        // physically be placed, and the placement decision is made by people
        // who are not reading the chart.
        if (saved.requiresIsolationWard()) {
            log.warn("AIRBORNE isolation started for patient {} at hospital {} — bed placement is constrained",
                patient.getId(), hospitalId);
        }
        return mapper.toDto(saved);
    }

    @Override
    public IsolationPrecautionResponseDTO discontinuePrecaution(UUID precautionId,
                                                               DiscontinuePrecautionRequestDTO request) {
        if (!StringUtils.hasText(request.getDiscontinuationReason())) {
            throw new com.example.hms.exception.FieldBusinessException("discontinuationReason", "isolation.precaution.liftReasonRequired");
        }
        // Review of #1944: under the row lock a closing stay also takes, so the two never write over each other.
        IsolationPrecaution precaution = loadScoped(precautionId);
        if (!precaution.isActive()) {
            throw new BusinessException("isolation.precaution.alreadyDiscontinued");
        }

        precaution.setEndedAt(LocalDateTime.now(clock));
        precaution.setDiscontinuationReason(request.getDiscontinuationReason());
        // QA D1226: who lifted it is the session (or a staff id the caller may
        // claim, checked by the one actor resolver), never null when the
        // screen names nobody - as the start records orderedBy.
        precaution.setDiscontinuedBy(com.example.hms.security.CallerIdentity.resolveActor(staffRepository,
            request.getDiscontinuedByStaffId(), com.example.hms.security.CallerIdentity.hospitalIdOf(precaution.getHospital())));

        return mapper.toDto(precautionRepository.save(precaution));
    }

    @Override
    @Transactional(readOnly = true)
    public List<IsolationPrecautionResponseDTO> getActiveForPatient(UUID patientId) {
        UUID hospitalId = requireHospital();
        patientChartAccess.require(patientId, hospitalId);
        return precautionRepository.findActiveForPatient(patientId).stream()
            .map(precaution -> toDto(precaution, hospitalId))
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<IsolationPrecautionResponseDTO> getHistoryForPatient(UUID patientId) {
        UUID hospitalId = requireHospital();
        patientChartAccess.require(patientId, hospitalId);
        return precautionRepository.findAllForPatient(patientId).stream()
            .map(precaution -> toDto(precaution, hospitalId))
            .toList();
    }

    // ── Guards and helpers ──────────────────────────────────────────────

    /** QA r126 A-04: a row still in force is lifted only where it was raised ({@link #loadScoped}). */
    private IsolationPrecautionResponseDTO toDto(IsolationPrecaution precaution, UUID actingHospitalId) {
        IsolationPrecautionResponseDTO dto = mapper.toDto(precaution);
        if (dto != null) {
            dto.setEndableHere(precaution.isActive() && precaution.getHospital() != null
                && Objects.equals(precaution.getHospital().getId(), actingHospitalId));
        }
        return dto;
    }

    /**
     * 404-not-403 — another hospital's precaution reads as a missing one. Read under its row lock
     * ({@code IsolationAtStayEnd} takes the same one): the row is as committed, never an earlier copy.
     */
    private IsolationPrecaution loadScoped(UUID precautionId) {
        IsolationPrecaution precaution = precautionRepository.findByIdForUpdate(precautionId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_NOT_FOUND, precautionId));
        UUID scope = roleValidator.requireActiveHospitalId();
        if (scope != null && precaution.getHospital() != null
            && !scope.equals(precaution.getHospital().getId())) {
            throw new ResourceNotFoundException(MSG_NOT_FOUND, precautionId);
        }
        return precaution;
    }

    /**
     * The admission is optional, but if one is named it must belong to this
     * patient at this hospital — otherwise a precaution could be hung off
     * somebody else's stay.
     */
    private Admission resolveAdmission(UUID admissionId, UUID patientId, UUID hospitalId) {
        if (admissionId == null) {
            return null;
        }
        Admission admission = admissionRepository.findById(admissionId)
            .orElseThrow(() -> new ResourceNotFoundException("admission.notFound", admissionId));
        boolean samePatient = admission.getPatient() != null
            && Objects.equals(admission.getPatient().getId(), patientId);
        boolean sameHospital = admission.getHospital() != null
            && Objects.equals(admission.getHospital().getId(), hospitalId);
        if (!samePatient || !sameHospital) {
            throw new ResourceNotFoundException("admission.notFound", admissionId);
        }
        // QA D1477: named on a stay that has ended, while another is open.
        admission.requireOpen();
        return admission;
    }

    private UUID requireHospital() {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            throw new BusinessException("isolation.precaution.hospitalRequired");
        }
        return hospitalId;
    }

    private Hospital hospitalRef(UUID hospitalId) {
        return hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", hospitalId));
    }
}
