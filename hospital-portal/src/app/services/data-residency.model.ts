/**
 * Region codes the platform recognises for tenant data-residency
 * tagging (MVP-9). Mirrors `OrganizationRegion` on the backend; keep
 * the two enums in lock-step when adding a code.
 */
export type OrganizationRegion =
  'BF' | 'CI' | 'SN' | 'GA' | 'CM' | 'BJ' | 'TG' | 'ML' | 'NE' | 'ML_OAPI' | 'EU' | 'US' | 'OTHER';

/**
 * Per-organization snapshot returned by the Data Residency console.
 */
export interface OrganizationRegionRow {
  organizationId: string;
  organizationName: string;
  organizationCode: string;
  region: OrganizationRegion;
}

/**
 * Body for the region-update endpoint.
 */
export interface OrganizationRegionUpdate {
  regionConfirmed: boolean;
  region: OrganizationRegion;
  /** Required (QA r82 D4709): the change is audited with it. */
  reason: string;
}

/**
 * QA r82 D4709: one change of an organisation's region, read from its audit
 * trail. `previousRegion` is null when the same region was confirmed again;
 * `reason` is null on changes recorded before it was required.
 */
export interface OrganizationRegionChange {
  changedAt: string;
  changedBy?: string | null;
  previousRegion: OrganizationRegion | null;
  newRegion: OrganizationRegion;
  reason: string | null;
}
