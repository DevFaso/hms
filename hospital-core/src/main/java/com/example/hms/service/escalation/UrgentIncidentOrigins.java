package com.example.hms.service.escalation;

import com.example.hms.model.Hospital;
import com.example.hms.model.ImagingReport;
import com.example.hms.model.LabResult;
import com.example.hms.model.Patient;
import com.example.hms.model.UrgentAlertIncident;
import com.example.hms.model.pro.ProResponse;
import com.example.hms.repository.ImagingReportRepository;
import com.example.hms.repository.LabResultRepository;
import com.example.hms.repository.pro.ProResponseRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * QA D4901 (r82): the record behind a register line whose alert does not live on the escalation table: a critical
 * imaging finding (the report), a critical questionnaire answer (the response) and a critical laboratory result
 * (the result). Their lines had no patient and « étapes : non enregistrées » even for the médecin-chef, so nobody
 * could follow them up. Each record holds its own ladder state; it is read here, with the patient, and only when the
 * record belongs to the register's hospital.
 */
@Component
@RequiredArgsConstructor
public class UrgentIncidentOrigins {

    /** What a register line needs from the record behind it. */
    public record Origin(UUID patientId, String patientName, LocalDateTime raisedAt, Integer stepsTaken,
                         LocalDateTime lastStepAt) {
    }

    private final ImagingReportRepository imagingReports;
    private final ProResponseRepository proResponses;
    private final LabResultRepository labResults;

    /** The origin of an incident of {@code sourceType} (an {@link UrgentAlertIncident} source), at the hospital. */
    public Optional<Origin> of(String sourceType, UUID sourceId, UUID hospitalId) {
        if (sourceType == null || sourceId == null || hospitalId == null) {
            return Optional.empty();
        }
        return switch (sourceType) {
            case UrgentAlertIncident.SOURCE_IMAGING_REPORT -> imagingReports.findById(sourceId)
                .filter(report -> at(report.getHospital(), hospitalId))
                .map(UrgentIncidentOrigins::imaging);
            case UrgentAlertIncident.SOURCE_PRO_RESPONSE -> proResponses.findById(sourceId)
                .filter(response -> at(response.getHospital(), hospitalId))
                .map(response -> new Origin(idOf(response.getPatient()), nameOf(response.getPatient()),
                    response.getNotifiedAt(), (int) response.getEscalationLevel(), response.getLastEscalationAt()));
            default -> Optional.empty();
        };
    }

    /** The origin of a critical laboratory result's incident, at the hospital that ordered it. */
    public Optional<Origin> ofLabResult(UUID labResultId, UUID hospitalId) {
        if (labResultId == null || hospitalId == null) {
            return Optional.empty();
        }
        return labResults.findById(labResultId)
            .filter(result -> result.getLabOrder() != null && at(result.getLabOrder().getHospital(), hospitalId))
            .map(UrgentIncidentOrigins::lab);
    }

    private static Origin imaging(ImagingReport report) {
        Patient patient = report.getImagingOrder() == null ? null : report.getImagingOrder().getPatient();
        Short level = report.getCriticalEscalationLevel();
        return new Origin(idOf(patient), nameOf(patient), report.getCriticalNotifiedAt(),
            level == null ? 0 : level.intValue(), report.getCriticalEscalatedAt());
    }

    private static Origin lab(LabResult result) {
        Patient patient = result.getLabOrder().getPatient();
        return new Origin(idOf(patient), nameOf(patient), result.getCriticalNotifiedAt(),
            (int) result.getCriticalEscalationLevel(), result.getCriticalEscalatedAt());
    }

    private static boolean at(Hospital hospital, UUID hospitalId) {
        return hospital != null && hospitalId.equals(hospital.getId());
    }

    private static UUID idOf(Patient patient) {
        return patient == null ? null : patient.getId();
    }

    private static String nameOf(Patient patient) {
        if (patient == null) {
            return null;
        }
        String name = patient.getFullName();
        return name == null || name.isBlank() ? null : name;
    }
}
