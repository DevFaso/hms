package com.example.hms.payload.dto.superadmin;

import com.example.hms.enums.OrganizationRegion;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Request body for {@code POST /super-admin/organizations/{id}/region}
 * (MVP-9 — gap #9 in docs/super-admin-gaps.md).
 *
 * <p>{@code region} is required so a typo in the JSON path (e.g. an
 * empty body) is rejected with HTTP 400 instead of silently no-oping.
 * {@code reason} is required (QA r82 D4709) and persisted in the audit row.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrganizationRegionUpdateRequestDTO {

    @NotNull(message = "{organizationRegion.region.required}")
    private OrganizationRegion region;

    /** QA r82 D4709: a region change is a compliance act; its reason is required and audited. */
    @NotBlank(message = "{organizationRegion.reason.required}")
    @Size(max = 1000, message = "{organizationRegion.reason.size}")
    private String reason;

    @jakarta.validation.constraints.AssertTrue(message = "{organizationRegion.confirmation.required}")
    private boolean regionConfirmed;
}
