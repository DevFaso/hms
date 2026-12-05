package com.example.hms.service.support;

import com.example.hms.payload.dto.LabResultResponseDTO;

import java.util.List;

/**
 * QA D4152 (r81, coordinator's decision 2026-11-28): what a hospital administrator reads of a critical lab result.
 * The escalation pages the administrator from its second round to get a clinician on the result, so the list says
 * which test, for which patient (the identity the administrator already reads), since when it has been paging,
 * whether it has been acknowledged and by whom. The value, its unit, ranges, grade, notes, trend, read-back values
 * and components stay clinical.
 *
 * <p>Rebuilt from a list of the fields the administrator needs: a field added to the clinical DTO later stays off
 * this copy until someone adds it here ({@code LabResultAdministrativeViewTest} fills every field and fails when a
 * clinical one comes out).
 */
public final class LabResultAdministrativeView {

    private LabResultAdministrativeView() {
    }

    public static LabResultResponseDTO criticalResult(LabResultResponseDTO clinical) {
        if (clinical == null) {
            return null;
        }
        return LabResultResponseDTO.builder()
            .id(clinical.getId())
            .labOrderId(clinical.getLabOrderId())
            .labOrderCode(clinical.getLabOrderCode())
            .orderPriority(clinical.getOrderPriority())
            .labTestCode(clinical.getLabTestCode())
            .labTestName(clinical.getLabTestName())
            .labTestDefinitionMissing(clinical.isLabTestDefinitionMissing())
            // QA D5020: the screens print « Non affiché » where the value would be.
            .valueWithheld(true)
            .patientId(clinical.getPatientId())
            .patientFullName(clinical.getPatientFullName())
            .patientMrn(clinical.getPatientMrn())
            .hospitalId(clinical.getHospitalId())
            .hospitalName(clinical.getHospitalName())
            .performingHospitalId(clinical.getPerformingHospitalId())
            .performingLabName(clinical.getPerformingLabName())
            .orderedByName(clinical.getOrderedByName())
            .resultDate(clinical.getResultDate())
            // Review of #1411 (F2): the id of the result a correction replaces carries no value; the page shows
            // « correction » with it.
            .supersedesResultId(clinical.getSupersedesResultId())
            .released(clinical.isReleased())
            .releasedAt(clinical.getReleasedAt())
            .acknowledged(clinical.isAcknowledged())
            .acknowledgedAt(clinical.getAcknowledgedAt())
            .acknowledgedBy(clinical.getAcknowledgedBy())
            .criticalNotifiedAt(clinical.getCriticalNotifiedAt())
            .criticalEscalatedAt(clinical.getCriticalEscalatedAt())
            .criticalEscalationLevel(clinical.getCriticalEscalationLevel())
            .criticalReadBackAt(clinical.getCriticalReadBackAt())
            .criticalReadBackBy(clinical.getCriticalReadBackBy())
            .criticalAckRole(clinical.getCriticalAckRole())
            .criticalAckChannel(clinical.getCriticalAckChannel())
            .createdAt(clinical.getCreatedAt())
            .updatedAt(clinical.getUpdatedAt())
            .build();
    }

    public static List<LabResultResponseDTO> criticalResults(List<LabResultResponseDTO> clinical) {
        return clinical == null ? List.of() : clinical.stream().map(LabResultAdministrativeView::criticalResult).toList();
    }

    /**
     * QA D5020 (class of D4152): any list of results an administrator reads (the platform dashboard's recent
     * results), with the same allowlist as the critical lists.
     */
    public static List<LabResultResponseDTO> results(List<LabResultResponseDTO> clinical) {
        return criticalResults(clinical);
    }
}
