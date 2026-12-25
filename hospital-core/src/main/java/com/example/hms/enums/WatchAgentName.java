package com.example.hms.enums;

/** The watch agents; each one follows the functions of its own area. */
public enum WatchAgentName {
    PHARMACY,
    BILLING,
    PRESCRIBING,
    LAB,
    STAYS,
    BLOOD_BANK,
    SIGN_IN,
    /** Messages to patients. It follows no request yet: it only has data checks ({@link WatchDataCheck}). */
    MESSAGES
}
