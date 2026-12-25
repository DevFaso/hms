package com.example.hms.service.allergy;

import com.example.hms.model.Patient;
import com.example.hms.repository.PatientAllergyRepository;
import com.example.hms.repository.PatientRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.UUID;

/**
 * One patient of {@link AllergySummaryReconcile}, in its own transaction so a
 * failure on one patient never rolls back the others (a separate bean: a
 * self-invoked {@code REQUIRES_NEW} is a no-op). It takes the patient's id and
 * loads everything it reads inside that transaction.
 */
@Component
@RequiredArgsConstructor
public class AllergySummaryReconcileWorker {

    public enum Outcome {
        /** The stored summary named a row that no longer counts; it was rewritten from the rows. */
        REWRITTEN,
        /** The stored summary already says what the rows say; nothing was written. */
        IN_SYNC,
        /** The patient has no allergy row: the text is the registration's own and is left alone. */
        NO_ROWS,
        /** The legacy import has not processed this patient's free text yet: it is not a summary, and is left alone. */
        NOT_IMPORTED_YET,
        /** No patient with that id. */
        MISSING
    }

    private final PatientRepository patientRepository;
    private final PatientAllergyRepository allergyRepository;
    private final PatientAllergySummarySync summarySync;
    private final LegacyAllergyImportLedger ledger;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Outcome reconcileOne(UUID patientId) {
        Patient patient = patientRepository.findByIdUnscoped(patientId).orElse(null);
        if (patient == null) {
            return Outcome.MISSING;
        }
        // The summary is derived only once rows exist. Without a row the column is what the
        // registration clerk typed, and rewriting it from no rows would erase it.
        if (allergyRepository.findByPatient_Id(patientId).isEmpty()) {
            return Outcome.NO_ROWS;
        }
        String before = patient.getAllergies();
        if (before != null && !before.isBlank() && !ledger.isDone(patientId)) {
            return Outcome.NOT_IMPORTED_YET;
        }
        String after = summarySync.refresh(patient);
        return Objects.equals(before, after) ? Outcome.IN_SYNC : Outcome.REWRITTEN;
    }
}
