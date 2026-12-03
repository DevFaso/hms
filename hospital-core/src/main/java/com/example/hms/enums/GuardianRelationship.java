package com.example.hms.enums;

/**
 * QA D4803 (r82): who a parent or guardian is to a minor, as the desk records it after an in-person check. The
 * family-access grant's {@link ProxyRelationship} keeps the coarser PARENT or LEGAL_GUARDIAN the record-access
 * rules read.
 */
public enum GuardianRelationship {
    FATHER,
    MOTHER,
    LEGAL_GUARDIAN;

    /** The relationship a family-access grant carries for this one. */
    public ProxyRelationship asProxyRelationship() {
        return this == LEGAL_GUARDIAN ? ProxyRelationship.LEGAL_GUARDIAN : ProxyRelationship.PARENT;
    }
}
