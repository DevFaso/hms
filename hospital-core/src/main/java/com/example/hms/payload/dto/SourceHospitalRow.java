package com.example.hms.payload.dto;

import java.util.UUID;

/**
 * A chart row that follows the patient across hospitals and so names the hospital it was recorded at.
 *
 * <p>QA J125-03: the printed record listed another hospital's visits, results and medicines under the
 * printing hospital's header with nothing to tell them apart. A row of this type is labelled with its
 * hospital wherever a document prints it ({@code PatientRecordPdfService.Pages#rows});
 * {@code PrintedRecordSourceHospitalGuardTest} keeps every such row type on this interface and every
 * printed section labelled.
 */
public interface SourceHospitalRow {

    /** The hospital the row was recorded at; {@code null} only for a legacy row without one. */
    UUID getHospitalId();

    String getHospitalName();
}
