package com.example.hms.service.allergy;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * QA r117 (RT-N, review of #1833): the stored allergy summary ({@code patients.allergies}, what the
 * patient portal, the apps and the nurse dashboard show) is rewritten at each allergy write. A row
 * marked refuted before that status stopped counting was never written again, so its summary still
 * names the allergen. This pass rewrites those summaries from the rows, through
 * {@link PatientAllergySummarySync}.
 *
 * <p>WHY a startup pass and not a migration: the column is encrypted at rest, so SQL cannot read or
 * write it (as for {@link LegacyAllergyTextBackfill}).
 *
 * <p>Bounded by its candidates: only patients who hold an ACTIVE row whose verification is refuted
 * or entered in error. An edit can no longer produce such a row (it is deactivated with its reason),
 * so the set is the rows that existed before, plus the rare entry created directly under one of
 * those statuses. Idempotent: a summary already in line with the rows is not written, so a later
 * start reads the same few patients and changes nothing. A patient with no row is never a candidate
 * and the worker leaves such a text alone. A patient whose free text the legacy import has not
 * processed yet is not a candidate either, in the query and again in the worker, whichever of the
 * two start-up passes runs first: that text is not a summary and may name allergens no row holds. One transaction per patient; a failure is logged with
 * the patient id only and never blocks the start. This is the one query on allergy rows outside
 * their repository, and it selects patient ids for this repair, never "the patient's allergies".
 */
@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(value = "app.allergies.summary-reconcile.enabled", havingValue = "true", matchIfMissing = true)
public class AllergySummaryReconcile {

    static final String CANDIDATES_SQL =
        "SELECT DISTINCT a.patient_id FROM clinical.patient_allergies a"
            + " WHERE a.active = true AND a.verification_status IN ('REFUTED', 'ENTERED_IN_ERROR')"
            // Free text the legacy import has not processed yet is not a derived summary: it may name
            // allergens no row holds. Such a patient waits for the import (its ledger, V315).
            + " AND NOT EXISTS (SELECT 1 FROM clinical.patients p WHERE p.id = a.patient_id"
            + " AND p.allergies IS NOT NULL AND p.allergies <> ''"
            + " AND NOT EXISTS (SELECT 1 FROM clinical.patient_allergy_legacy_imports l WHERE l.patient_id = p.id))";

    private final JdbcTemplate jdbcTemplate;
    private final AllergySummaryReconcileWorker worker;

    /** What one pass did, in patients. */
    public record Summary(int candidates, Map<AllergySummaryReconcileWorker.Outcome, Integer> outcomes, int failed) {
        public int count(AllergySummaryReconcileWorker.Outcome outcome) {
            return outcomes.getOrDefault(outcome, 0);
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void run() {
        pass();
    }

    /** The whole pass, synchronously; {@code null} when the candidates could not be listed. */
    public Summary pass() {
        List<UUID> candidates;
        try {
            candidates = jdbcTemplate.query(CANDIDATES_SQL, (rs, i) -> rs.getObject(1, UUID.class));
        } catch (DataAccessException ex) {
            log.error("Allergy summary reconcile could not list candidates: {}", ex.getMessage());
            return null;
        }
        Map<AllergySummaryReconcileWorker.Outcome, Integer> outcomes =
            new EnumMap<>(AllergySummaryReconcileWorker.Outcome.class);
        int failed = 0;
        for (UUID patientId : candidates) {
            try {
                outcomes.merge(worker.reconcileOne(patientId), 1, Integer::sum);
            } catch (RuntimeException ex) {
                failed++;
                log.warn("Allergy summary reconcile failed for patient {}: {}", patientId, ex.getMessage());
            }
        }
        Summary summary = new Summary(candidates.size(), outcomes, failed);
        if (!candidates.isEmpty()) {
            log.info("Allergy summary reconcile: {} candidate(s), {} rewritten, {} already in line, {} failed",
                summary.candidates(), summary.count(AllergySummaryReconcileWorker.Outcome.REWRITTEN),
                summary.count(AllergySummaryReconcileWorker.Outcome.IN_SYNC), summary.failed());
        }
        return summary;
    }
}
