package com.example.hms.payload.dto.lab;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "Simplified lab result entry for patient dashboards.")
public class PatientLabResultResponseDTO {

    private UUID id;
    private String testName;
    private String testCode;
    private String value;
    private String unit;
    private String referenceRange;
    /**
     * NORMAL / ABNORMAL / ABNORMAL_LOW / ABNORMAL_HIGH / CRITICAL, or PENDING
     * while unreleased.
     */
    private String status;
    /**
     * Whether the lab has released this result. On the patient-facing path an
     * unreleased row carries no value; on the staff path it may carry a
     * preliminary one, and this flag is what lets a UI label it as such.
     */
    private boolean released;
    /**
     * QA D5020: true on an administrator's copy, where the value, unit and reading are withheld; a screen prints
     * « Non affiché » instead of an empty cell.
     */
    private boolean valueWithheld;
    /**
     * QA D1016: this result corrects one the laboratory had already released
     * (the patient may have read the old value). The portal marks it.
     */
    private boolean corrected;
    /**
     * True when no configured reference range is in this result's unit, so
     * nothing graded it against the hospital's range. A NORMAL status on such
     * a row means only that no abnormal flag was recorded; a reader must not
     * present it as "within normal range".
     */
    private boolean unitMismatch;

    /** QA D1394: a range applies but the value does not settle a grade against it. */
    private boolean gradeUnknown;
    private LocalDateTime collectedAt;
    private LocalDateTime resultedAt;
    private String orderedBy;
    private String performedBy;
    private String category;
    private String notes;
    /** E9 provenance — the hospital that resulted the row; equals the acting hospital for a local row. */
    private UUID hospitalId;
    private String hospitalName;
}
