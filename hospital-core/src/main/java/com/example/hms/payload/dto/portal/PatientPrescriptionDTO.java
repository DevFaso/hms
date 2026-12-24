package com.example.hms.payload.dto.portal;

import com.example.hms.payload.dto.PrescriptionResponseDTO;
import com.fasterxml.jackson.annotation.JsonIncludeProperties;
import org.springframework.beans.BeanUtils;

/**
 * A prescription as its patient receives it. It is the staff type, so every read that answers with
 * {@link PrescriptionResponseDTO} can hand it out, but only the properties listed here are written
 * to the JSON: a field the patient does not get is absent, never sent as a default {@code false}
 * (the staff type's workflow flags are primitives, and a primitive left unset still serialises).
 *
 * <p>{@code PatientSafeView.prescription} decides the values; this list decides the keys.
 * {@code PatientPortalFieldSetGuardTest} pins the list with a reason per field.
 */
@JsonIncludeProperties({
    "id", "patientId", "patientFullName", "staffFullName", "encounterId", "hospitalId", "hospitalName",
    "medicationName", "medicationDisplayName", "dosage", "frequency", "prnMinIntervalHours", "asNeeded",
    "duration", "route", "medicationForm", "instructions", "notes", "quantity", "quantityUnit",
    "refillsAllowed", "refillsRemaining", "refillsUsed", "status", "stoppedAfterAllergyReview",
    "controlledSubstance", "takeHome", "signatureValue", "signatureAlgorithm", "signedAt",
    "pharmacyId", "pharmacyName", "pharmacyContact", "readyForCollectionAt", "readyForCollectionPharmacyName",
    "dispatchChannel", "dispatchStatus", "dispatchedAt", "lastPharmacyEvent", "lastPharmacyEventAt",
    "withdrawalReason", "createdAt", "updatedAt"
})
public class PatientPrescriptionDTO extends PrescriptionResponseDTO {

    /** The patient's copy of a prescription already reduced to the patient's values. */
    public static PatientPrescriptionDTO of(PrescriptionResponseDTO patientValues) {
        PatientPrescriptionDTO copy = new PatientPrescriptionDTO();
        BeanUtils.copyProperties(patientValues, copy);
        return copy;
    }
}
