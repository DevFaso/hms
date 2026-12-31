package com.example.hms.enums;

/** QA r128 (V831): why a visit's billing is looked at again after its checkout ({@code CountedCareRecharge}). */
public enum CountedCareRechargeReason {
    /** A line counted for the visit stopped billing its care (invoice cancelled, credit note): the visit is charged. */
    STOPPED,
    /** An invoice naming no visit was issued for the patient: what it bills leaves the visit's draft. */
    BILLED_ELSEWHERE
}
