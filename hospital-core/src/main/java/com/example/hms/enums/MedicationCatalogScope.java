package com.example.hms.enums;

/**
 * QA r82 D5150: where a proposed new catalogue entry belongs, chosen explicitly by its author. The server
 * honours the choice and never infers it from the acting hospital: a super-admin pinned to a hospital who adds a
 * medicine made a national entry without being told.
 */
public enum MedicationCatalogScope {
    /** The acting hospital's own catalogue (or the hospital the request names, for a super-admin). */
    HOSPITAL,
    /**
     * The national list, shared by every hospital. Always a proposal: a platform administrator other than its
     * author approves it.
     */
    NATIONAL
}
