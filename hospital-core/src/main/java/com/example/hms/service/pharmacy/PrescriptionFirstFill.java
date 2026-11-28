package com.example.hms.service.pharmacy;

import com.example.hms.enums.DispenseStatus;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.model.Prescription;
import com.example.hms.repository.pharmacy.DispenseRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * QA D4198 (r81, r82): a renewal renews a fill. An order nobody has filled yet was renewable: the patient asked for a
 * renewal of a new, unfilled order (201 REQUESTED) and the prescriber was asked to answer it. A prescription has had
 * its first fill when one of its fills left the counter, whole or in part, or when its status says it was filled
 * (a partner pharmacy's fill leaves no fill row here).
 */
@Component
@RequiredArgsConstructor
public class PrescriptionFirstFill {

    /** The fills that left the counter. */
    static final Set<DispenseStatus> HANDED_OVER = EnumSet.of(DispenseStatus.COMPLETED, DispenseStatus.PARTIAL);

    /**
     * The prescription statuses that say the order already left the pharmacy (filled here, in part, at a partner, or
     * printed for the patient to fill at an outside pharmacy, which leaves no fill row here). The statuses the order
     * review, the FHIR mapping and the MAR read as an order that left the pharmacy are all here.
     */
    static final Set<PrescriptionStatus> FILLED_STATUSES = EnumSet.of(PrescriptionStatus.DISPENSED,
            PrescriptionStatus.PARTIALLY_FILLED, PrescriptionStatus.PARTNER_DISPENSED,
            PrescriptionStatus.PRINTED_FOR_PATIENT);

    private final DispenseRepository dispenseRepository;

    /** Whether the prescription has been filled at least once. */
    @Transactional(readOnly = true)
    public boolean filled(Prescription prescription) {
        if (prescription == null) {
            return false;
        }
        return FILLED_STATUSES.contains(prescription.getStatus())
                || dispenseRepository.existsByPrescription_IdAndStatusIn(prescription.getId(), HANDED_OVER);
    }

    /** The prescriptions among {@code prescriptions} filled at least once, in one read. */
    @Transactional(readOnly = true)
    public Set<UUID> filledAmong(Collection<Prescription> prescriptions) {
        if (prescriptions == null || prescriptions.isEmpty()) {
            return Set.of();
        }
        Set<UUID> filled = new HashSet<>(dispenseRepository.findPrescriptionIdsWithStatusIn(
                prescriptions.stream().map(Prescription::getId).toList(), HANDED_OVER));
        prescriptions.stream().filter(rx -> FILLED_STATUSES.contains(rx.getStatus()))
                .forEach(rx -> filled.add(rx.getId()));
        return filled;
    }
}
