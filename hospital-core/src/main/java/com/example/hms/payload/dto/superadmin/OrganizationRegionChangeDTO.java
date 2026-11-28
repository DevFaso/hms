package com.example.hms.payload.dto.superadmin;

import com.example.hms.enums.OrganizationRegion;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * QA r82 D4709: one entry of an organization's region history, read back from
 * its {@code ORGANIZATION_REGION_UPDATED} audit rows. Codes only (the console
 * names them); {@code previousRegion} is null when the region was reaffirmed.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrganizationRegionChangeDTO {

    private LocalDateTime changedAt;
    /** Who changed it, as the audit row recorded the actor. */
    private String changedBy;
    /** The region before the change; null when the same region was confirmed again. */
    private OrganizationRegion previousRegion;
    private OrganizationRegion newRegion;
    /** The reason given; null on rows written before it was required. */
    private String reason;
}
