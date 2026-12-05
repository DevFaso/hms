package com.example.hms.service.support;

import com.example.hms.payload.dto.MicroCultureResponseDTO;
import com.example.hms.payload.dto.chartreview.ChartReviewDTO;
import com.example.hms.payload.dto.clinical.AfterVisitSummaryDTO;
import com.example.hms.payload.dto.lab.PatientLabResultResponseDTO;

import java.util.List;

/**
 * QA D5020 (class of D4152, coordinator's decision 2026-11-28): what an administrator (a hospital admin or a
 * super-admin holding no lab-value role of their own, {@code ClinicalActor#isAdministrativeLabReader}) reads of a
 * lab result on every screen that lists one: which test, for which patient, when, its release and correction
 * state, who ordered and performed it. The value, its unit, range, abnormal flag, notes, organisms and
 * susceptibilities stay clinical.
 *
 * <p>One method per result shape. The full {@code LabResultResponseDTO} goes through
 * {@link LabResultAdministrativeView}. {@code AdministrativeLabValueGuardTest} fails when a route an administrator
 * reaches carries a result-value field that none of these removes.
 */
public final class LabValueRedaction {

    private LabValueRedaction() {
    }

    /** The staff and patient lab list rows ({@code /patients/{id}/lab-results}). */
    public static List<PatientLabResultResponseDTO> patientLabResults(List<PatientLabResultResponseDTO> rows) {
        if (rows == null) {
            return List.of();
        }
        for (PatientLabResultResponseDTO row : rows) {
            if (row != null) {
                row.setValue(null);
                row.setUnit(null);
                row.setReferenceRange(null);
                row.setNotes(null);
                // NORMAL / ABNORMAL / CRITICAL is a reading of the value; PENDING (unreleased) says nothing of it.
                if (row.getStatus() != null && !"PENDING".equals(row.getStatus())) {
                    row.setStatus(null);
                }
                row.setUnitMismatch(false);
                row.setGradeUnknown(false);
            }
        }
        return rows;
    }

    /** The Results tab of the chart review (its timeline line is built from these rows). */
    public static void chartResults(List<ChartReviewDTO.ResultEntryDTO> rows) {
        if (rows == null) {
            return;
        }
        for (ChartReviewDTO.ResultEntryDTO row : rows) {
            if (row != null) {
                row.setResultValue(null);
                row.setResultUnit(null);
                row.setAbnormalFlag(null);
                row.setAbnormalDirection(null);
            }
        }
    }

    /** The results of the tests ordered at a visit, on the after-visit summary. */
    public static AfterVisitSummaryDTO afterVisitSummary(AfterVisitSummaryDTO summary) {
        if (summary == null || summary.getOrderedTests() == null) {
            return summary;
        }
        for (AfterVisitSummaryDTO.OrderedTest test : summary.getOrderedTests()) {
            if (test != null && test.getResults() != null) {
                for (AfterVisitSummaryDTO.TestResult result : test.getResults()) {
                    if (result != null) {
                        result.setValue(null);
                        result.setUnit(null);
                        result.setReferenceRange(null);
                        result.setAbnormalFlag(null);
                    }
                }
            }
        }
        return summary;
    }

    /**
     * A culture report: the specimen, the order, the patient, the status and who finalised it. The growth, Gram
     * stain, organisms, susceptibilities, notes and the earlier versions stay clinical.
     */
    public static MicroCultureResponseDTO microCulture(MicroCultureResponseDTO clinical) {
        if (clinical == null) {
            return null;
        }
        return MicroCultureResponseDTO.builder()
            .id(clinical.getId())
            .labOrderId(clinical.getLabOrderId())
            .labOrderCode(clinical.getLabOrderCode())
            .labTestName(clinical.getLabTestName())
            .patientId(clinical.getPatientId())
            .patientName(clinical.getPatientName())
            .hospitalId(clinical.getHospitalId())
            .hospitalName(clinical.getHospitalName())
            .specimenId(clinical.getSpecimenId())
            .specimenAccessionNumber(clinical.getSpecimenAccessionNumber())
            .specimenSource(clinical.getSpecimenSource())
            .collectedAt(clinical.getCollectedAt())
            .status(clinical.getStatus())
            .finalizedAt(clinical.getFinalizedAt())
            .finalizedByName(clinical.getFinalizedByName())
            .correctedAt(clinical.getCorrectedAt())
            .correctedByName(clinical.getCorrectedByName())
            .reportedByName(clinical.getReportedByName())
            .createdAt(clinical.getCreatedAt())
            .updatedAt(clinical.getUpdatedAt())
            .latestOnOrder(clinical.getLatestOnOrder())
            .otherReportsOnOrder(clinical.getOtherReportsOnOrder() == null ? null
                : clinical.getOtherReportsOnOrder().stream()
                    .map(other -> MicroCultureResponseDTO.OtherReport.builder()
                        .id(other.getId())
                        .status(other.getStatus())
                        .specimenAccessionNumber(other.getSpecimenAccessionNumber())
                        .createdAt(other.getCreatedAt())
                        .build())
                    .toList())
            .build();
    }

    public static List<MicroCultureResponseDTO> microCultures(List<MicroCultureResponseDTO> clinical) {
        return clinical == null ? List.of() : clinical.stream().map(LabValueRedaction::microCulture).toList();
    }
}
