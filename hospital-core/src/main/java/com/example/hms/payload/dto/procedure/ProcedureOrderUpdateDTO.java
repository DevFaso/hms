package com.example.hms.payload.dto.procedure;

import com.example.hms.enums.ProcedureOrderStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProcedureOrderUpdateDTO {

    private ProcedureOrderStatus status;

    private LocalDateTime scheduledDatetime;

    private Boolean consentObtained;

    private LocalDateTime consentObtainedAt;

    private String consentObtainedBy;

    private String consentFormLocation;

    private Boolean siteMarked;

    private String cancellationReason;

    private String operativeNote;

    /** QA r115: why an act that needs a consent starts with none recorded. */
    @jakarta.validation.constraints.Size(max = 2000, message = "{procedureOrder.start.reason.size}")
    private String startWithoutConsentReason;

    private boolean checklistConfirmed;
    private boolean procedureConfirmed;
}
