package com.example.hms.service.support;

import com.example.hms.enums.EncounterStatus;
import com.example.hms.model.Encounter;
import com.example.hms.repository.EncounterRepository;

import java.util.Comparator;
import java.util.Optional;
import java.util.UUID;

/**
 * QA r115: the visit an order belongs to when its form names none. The acts and transfusion pages have no visit field,
 * so an order of a patient in the building was filed on no visit and no checkout billed it. As the imaging order
 * already does (QA D972), it is filed on the patient's latest open visit at this hospital; with none open it stands
 * alone, and is billed on its own once carried out ({@code OrderChargeService}).
 */
public final class OpenVisits {

    private OpenVisits() {
    }

    public static Optional<Encounter> latestOf(EncounterRepository encounters, UUID patientId, UUID hospitalId) {
        return encounters.findByPatient_IdAndHospital_IdAndStatusNotIn(patientId, hospitalId, EncounterStatus.CLOSED)
            .stream()
            .filter(visit -> visit.getEncounterDate() != null && !visit.isPrescriptionAnchor())
            .max(Comparator.comparing(Encounter::getEncounterDate));
    }
}
