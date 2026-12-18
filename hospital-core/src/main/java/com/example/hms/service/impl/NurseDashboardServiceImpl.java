package com.example.hms.service.impl;

import com.example.hms.enums.PatientStayStatus;
import com.example.hms.mapper.PatientMapper;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.payload.dto.PatientResponseDTO;
import com.example.hms.payload.dto.nurse.NursePatientNameRow;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.service.NurseDashboardService;
import com.example.hms.service.PatientVitalSignService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class NurseDashboardServiceImpl implements NurseDashboardService {

    private final PatientHospitalRegistrationRepository registrationRepository;
    private final PatientMapper patientMapper;
    private final PatientVitalSignService patientVitalSignService;
    private final com.example.hms.repository.PatientAllergyRepository patientAllergyRepository;
    private final com.example.hms.service.recordaccess.RecordAccessPolicy recordAccessPolicy;

    @Override
    public List<PatientResponseDTO> getPatientsForNurse(UUID nurseUserId,
                                                        UUID hospitalId,
                                                        LocalDate inhouseDate) {
        List<PatientHospitalRegistration> registrations =
            registrationRepository.findActiveForHospitalWithPatient(hospitalId);

        List<PatientHospitalRegistration> selected = registrations.stream()
            .filter(reg -> matchesAssignment(reg, nurseUserId))
            .filter(reg -> isInHouseOn(reg, inhouseDate))
            .sorted(Comparator.comparing(PatientHospitalRegistration::getRegistrationDate,
                Comparator.nullsLast(Comparator.reverseOrder())))
            .toList();
        List<PatientResponseDTO> mapped = patientMapper.toPatientDTOs(
            selected.stream().map(PatientHospitalRegistration::getPatient).toList(), hospitalId);
        // Busy screens: the opt-outs and the latest vitals of the whole list, read once (were two
        // statements a patient: 100 000 for a register of 50 000).
        List<UUID> patientIds = selected.stream().map(PatientHospitalRegistration::getPatient)
            .filter(java.util.Objects::nonNull).map(Patient::getId).filter(java.util.Objects::nonNull).toList();
        java.util.Set<UUID> optedOut = new java.util.HashSet<>();
        for (int from = 0; from < patientIds.size(); from += READ_CHUNK) {
            optedOut.addAll(patientAllergyRepository.findPatientsWithActiveSharingOptOut(
                patientIds.subList(from, Math.min(from + READ_CHUNK, patientIds.size()))));
        }
        java.util.Map<UUID, PatientResponseDTO.VitalSnapshot> latestVitals = hospitalId == null
            ? java.util.Map.of() : patientVitalSignService.getLatestSnapshots(patientIds, hospitalId);
        for (int index = 0; index < selected.size(); index++) {
            enrichRegistration(selected.get(index), mapped.get(index), optedOut, hospitalId, latestVitals);
        }
        return mapped;
    }

    /** Patients per statement of the list's batch reads. */
    private static final int READ_CHUNK = 500;

    @Override
    public List<PatientResponseDTO> getPatientNamesForNurse(UUID nurseUserId, UUID hospitalId) {
        return registrationRepository.findActiveNamesForHospital(hospitalId).stream()
            .filter(row -> matchesAssignment(row.readyByStaffId(), nurseUserId))
            .sorted(Comparator.comparing(NursePatientNameRow::registrationDate,
                Comparator.nullsLast(Comparator.reverseOrder())))
            .map(NurseDashboardServiceImpl::nameOnly)
            .toList();
    }

    /** The name {@link #enrichRegistration} shows: the live name first, the registration's copy as a fallback. */
    private static PatientResponseDTO nameOnly(NursePatientNameRow row) {
        String live = java.util.stream.Stream.of(row.firstName(), row.middleName(), row.lastName())
            .filter(part -> part != null && !part.isBlank())
            .map(String::trim)
            .collect(java.util.stream.Collectors.joining(" "));
        return PatientResponseDTO.builder()
            .id(row.patientId())
            .firstName(row.firstName())
            .middleName(row.middleName())
            .lastName(row.lastName())
            .displayName(live.isEmpty() ? row.registrationName() : live)
            .build();
    }

    private boolean matchesAssignment(PatientHospitalRegistration registration, UUID nurseUserId) {
        return matchesAssignment(registration.getReadyByStaffId(), nurseUserId);
    }

    private boolean matchesAssignment(UUID readyBy, UUID nurseUserId) {
        if (nurseUserId == null) {
            return true;
        }
        if (readyBy != null) {
            return nurseUserId.equals(readyBy);
        }
        return true;
    }

    private boolean isInHouseOn(PatientHospitalRegistration registration, LocalDate inhouseDate) {
        if (inhouseDate == null) {
            return true;
        }
        LocalDate registrationDate = registration.getRegistrationDate();
        if (registrationDate == null) {
            return true;
        }
        if (registration.getStayStatus() == PatientStayStatus.DISCHARGED) {
            return false;
        }
        return !registrationDate.isAfter(inhouseDate);
    }

    private PatientResponseDTO enrichRegistration(PatientHospitalRegistration registration, PatientResponseDTO dto,
                                                  java.util.Set<UUID> optedOut, UUID listHospitalId,
                                                  java.util.Map<UUID, PatientResponseDTO.VitalSnapshot> latestVitals) {
        Patient patient = registration.getPatient();
        UUID hospitalId = registration.getHospital() != null ? registration.getHospital().getId() : null;
        // QA D110: an opted-out patient's allergy summary narrows to this hospital's rows.
        // QA D504 (round 2): and the row carries the flag so the dashboard can say so.
        if (patient != null && patient.getId() != null && hospitalId != null
                && com.example.hms.service.allergy.AllergySharingVisibility.foreignRowsWithheld(
                    optedOut.contains(patient.getId()), recordAccessPolicy,
                    com.example.hms.security.context.HospitalContextHolder.getContextOrEmpty().getPrincipalUserId(),
                    patient.getId(), hospitalId)) {
            dto.setAllergiesWithheld(true);
            dto.setRecordsWithheld(true);
        }
        if (dto.isAllergiesWithheld() && dto.getAllergies() != null) {
            dto.setAllergies(com.example.hms.service.allergy.PatientAllergySummarySync.summarize(
                patientAllergyRepository.findByPatient_IdAndHospital_Id(patient.getId(), hospitalId)));
        }

        String patientFullName = Optional.ofNullable(patient)
            .map(Patient::getFullName)
            .orElse(null);
        // QA D1036 (sibling): the live name first, the registration's copy as a fallback.
        dto.setDisplayName(firstNonNull(trimToNull(patientFullName),
            trimToNull(registration.getPatientFullName()),
            dto.getPatientName()));
        dto.setRoom(firstNonNull(trimToNull(registration.getCurrentBed()), trimToNull(registration.getCurrentRoom())));
        dto.setBed(trimToNull(registration.getCurrentBed()));
        dto.setMrn(registration.getMrn());

        if (dto.getUsername() == null && patient != null && patient.getUser() != null) {
            dto.setUsername(patient.getUser().getUsername());
        }

        PatientResponseDTO.VitalSnapshot vitals = hospitalId != null && hospitalId.equals(listHospitalId)
            ? resolveVitals(patient, latestVitals, dto.getLastVitals())
            : resolveVitals(patient, hospitalId, dto.getLastVitals());
        dto.setLastVitals(vitals);
        if (vitals.getHeartRate() != null) {
            dto.setHr(vitals.getHeartRate());
        }
        if (vitals.getBloodPressure() != null) {
            dto.setBp(vitals.getBloodPressure());
        }
        if (vitals.getSpo2() != null) {
            dto.setSpo2(vitals.getSpo2());
        }

        dto.setFlags(buildFlags(registration, dto.getAllergies()));
        dto.setRisks(buildRisks(registration, patient));
        return dto;
    }

    /** {@link #resolveVitals(Patient, UUID, PatientResponseDTO.VitalSnapshot)} from the list's batch read. */
    private static PatientResponseDTO.VitalSnapshot resolveVitals(
            Patient patient, java.util.Map<UUID, PatientResponseDTO.VitalSnapshot> latestVitals,
            PatientResponseDTO.VitalSnapshot fallback) {
        PatientResponseDTO.VitalSnapshot latest = patient == null ? null : latestVitals.get(patient.getId());
        if (latest != null) {
            return latest;
        }
        return fallback != null ? fallback : PatientResponseDTO.VitalSnapshot.builder().build();
    }

    private PatientResponseDTO.VitalSnapshot resolveVitals(Patient patient,
                                                           UUID hospitalId,
                                                           PatientResponseDTO.VitalSnapshot fallback) {
        if (patient == null) {
            return fallback != null ? fallback : PatientResponseDTO.VitalSnapshot.builder().build();
        }
        Optional<PatientResponseDTO.VitalSnapshot> snapshot = patientVitalSignService
            .getLatestSnapshot(patient.getId(), hospitalId);
        return snapshot.orElseGet(() -> fallback != null
            ? fallback
            : PatientResponseDTO.VitalSnapshot.builder().build());
    }

    private List<String> buildFlags(PatientHospitalRegistration registration, String visibleAllergies) {
        List<String> flags = new ArrayList<>();
        if (registration.getStayStatus() == PatientStayStatus.READY_FOR_DISCHARGE) {
            flags.add("Ready for discharge");
        }
        if (visibleAllergies != null && !visibleAllergies.isBlank()) {
            flags.add("Allergies noted");
        }
        if (!registration.isActive()) {
            flags.add("Inactive registration");
        }
        return flags;
    }

    private List<String> buildRisks(PatientHospitalRegistration registration, Patient patient) {
        List<String> risks = new ArrayList<>();
        if (registration.getStayStatus() == PatientStayStatus.HOLD) {
            risks.add("Hold status");
        }
        if (registration.getStayStatus() == PatientStayStatus.TRANSFERRED) {
            risks.add("Transferred");
        }
        if (patient != null && patient.getMedicalHistorySummary() != null && !patient.getMedicalHistorySummary().isBlank()) {
            risks.add("Review history");
        }
        return risks;
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String firstNonNull(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }
}
