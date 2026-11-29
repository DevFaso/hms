package com.example.hms.payload.dto.billing;

import com.example.hms.validation.NoCardNumber;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;

/**
 * QA D4850 (r82): a sent bordereau's send date corrected by finance, with the reason. Only the date changes: the
 * number, the lines and the amounts stay as they were sent.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InsurerClaimSendDateRequestDTO {

    @NotNull(message = "{billing.claim.submittedOnRequired}")
    private LocalDate submittedOn;

    @NotBlank(message = "{billing.claim.reasonRequired}")
    @Size(max = 500, message = "{billing.claim.reasonTooLong}")
    @NoCardNumber
    private String reason;
}
