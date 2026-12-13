package com.example.hms.payload.dto.pharmacy;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * QA R97-28: a quantity of a controlled drug discarded at administration that no lot could be attributed to
 * (no fill of the prescription at the hospital, or fills from several lots). Read from the administration
 * itself; it moves no balance and names no lot. Listed on the register for reconciliation.
 */
public record ControlledRegisterUnattributedWasteDTO(
        UUID administrationId,
        LocalDateTime occurredAt,
        String medicationName,
        /** The unit the prescription names, when it names one. */
        String unit,
        BigDecimal quantityDrawn,
        BigDecimal quantityGiven,
        BigDecimal quantityDiscarded,
        /** The patient of the dose: the restricted-chart masking attributes the row through it. */
        UUID patientId,
        String patientName,
        /** Her record number at the pharmacy's hospital, so two patients of one name are told apart. */
        String patientMrn,
        String administeredBy,
        String witnessedBy) {
}
