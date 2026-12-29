package com.example.hms.service.integration;

import com.example.hms.model.integration.Dhis2PeriodType;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Builds aggregate data values to send to DHIS2 for a hospital and a
 * reporting period: vaccination counts (CVX-coded) and the indicators of
 * {@link Dhis2Indicators} (consultations, deaths, stillbirths, deliveries,
 * diagnoses). What is sent is what the dataset's active mappings name;
 * anything without a mapping is not sent.
 *
 * <p><strong>Privacy contract:</strong> implementations MUST NOT
 * include any patient identifier on the returned values. Only counts,
 * sums, and DHIS2-side identifiers are permitted. A regression test
 * locks the field set on {@link AggregatedDataValue}.
 */
public interface DhisAdxAggregator {

    /** Result of one aggregation pass. */
    record AggregationResult(
            List<AggregatedDataValue> values,
            int skippedCount,
            String orgUnitUid) {
    }

    /**
     * Compute immunization counts (CVX → DHIS2 dataElement) for the
     * given hospital + dataset + period.
     *
     * @param hospitalId   hospital whose data to aggregate
     * @param datasetUid   DHIS2 dataset UID — used to find applicable mappings
     * @param periodType   monthly / weekly / yearly
     * @param periodStart  inclusive period start (caller-resolved from periodIso)
     * @param periodEnd    inclusive period end
     * @return aggregated values + count of vaccine codes that had no
     *         mapping (logged at INFO and recorded on the run row)
     */
    AggregationResult aggregateImmunizations(UUID hospitalId,
                                             String datasetUid,
                                             Dhis2PeriodType periodType,
                                             LocalDate periodStart,
                                             LocalDate periodEnd);

    /**
     * Compute the indicators of {@link Dhis2Indicators} that the dataset maps for this period
     * type: one value per active mapping, <strong>zero included</strong> (a mapped indicator with
     * nothing recorded is reported as 0, so a figure corrected down to nothing is corrected in
     * DHIS2 too). An indicator without a mapping is not computed and not sent.
     *
     * <p>Each figure comes from the code behind the screen that shows it, so the two cannot
     * disagree: see docs/dhis2-adx.md.
     *
     * @return the values + the count of mappings that could not be honoured (an unknown indicator
     *         or disease name, or an ICD-10 code that is counted under a listed disease)
     */
    AggregationResult aggregateIndicators(UUID hospitalId,
                                          String datasetUid,
                                          Dhis2PeriodType periodType,
                                          LocalDate periodStart,
                                          LocalDate periodEnd);

    /**
     * Everything one export sends: {@link #aggregateImmunizations} and
     * {@link #aggregateIndicators} together. Values that share a dataElement and a
     * categoryOptionCombo are summed into one (several ICD-10 codes mapped to one DHIS2
     * "diagnosis group" element), since DHIS2 holds one value per element, combo, unit and period.
     */
    AggregationResult aggregate(UUID hospitalId,
                                String datasetUid,
                                Dhis2PeriodType periodType,
                                LocalDate periodStart,
                                LocalDate periodEnd);
}
