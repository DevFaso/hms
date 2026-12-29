package com.example.hms.service.integration;

import com.example.hms.model.integration.Dhis2ExportRun;
import com.example.hms.model.integration.Dhis2PeriodType;
import java.util.UUID;

/**
 * High-level entry point for triggering DHIS2 ADX exports. Wraps:
 * aggregate -> persist run+outbox -> ADX XML -> HTTP POST -> reconcile.
 *
 * <p>One export sends everything the dataset maps: vaccination counts and
 * the indicators of {@link Dhis2Indicators}. Totals only.
 */
public interface DhisAdxExportService {

    /**
     * Trigger an aggregate export for one hospital + dataset
     * + period.
     *
     * @param hospitalId   tenant the export belongs to
     * @param datasetUid   DHIS2 dataset UID (must have at least one
     *                     {@link com.example.hms.model.integration.Dhis2DataElementMapping})
     * @param periodType   monthly / weekly / yearly — must match the
     *                     period_type on facility config and mapping rows
     * @param periodIso    DHIS2-canonical period token (YYYYMM | YYYYW## | YYYY); e.g. {@code 202604}
     * @param staffId      optional staff who triggered the run (null for scheduler)
     * @return persisted run with terminal status (SUCCESS / PARTIAL / FAILED)
     */
    Dhis2ExportRun triggerExport(UUID hospitalId,
                                              String datasetUid,
                                              Dhis2PeriodType periodType,
                                              String periodIso,
                                              UUID staffId);
}
