package com.example.hms.service.pharmacy;

import com.example.hms.enums.DispenseStatus;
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
 * its first fill when one of its fills left the counter, whole or in part.
 */
@Component
@RequiredArgsConstructor
public class PrescriptionFirstFill {

    /** The fills that left the counter. */
    static final Set<DispenseStatus> HANDED_OVER = EnumSet.of(DispenseStatus.COMPLETED, DispenseStatus.PARTIAL);

    private final DispenseRepository dispenseRepository;

    /** Whether the prescription has been filled at least once. */
    @Transactional(readOnly = true)
    public boolean filled(UUID prescriptionId) {
        return prescriptionId != null
                && dispenseRepository.existsByPrescription_IdAndStatusIn(prescriptionId, HANDED_OVER);
    }

    /** The prescriptions among {@code prescriptionIds} filled at least once, in one read. */
    @Transactional(readOnly = true)
    public Set<UUID> filledAmong(Collection<UUID> prescriptionIds) {
        if (prescriptionIds == null || prescriptionIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(dispenseRepository.findPrescriptionIdsWithStatusIn(prescriptionIds, HANDED_OVER));
    }
}
