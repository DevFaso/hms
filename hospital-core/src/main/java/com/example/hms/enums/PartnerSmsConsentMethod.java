package com.example.hms.enums;

/**
 * K4-M3 rule (a): how the patient's consent to an SMS offer to a partner pharmacy was given.
 * <ul>
 *   <li>{@link #VERBAL_ATTESTED}: said at the desk, attested in the system by the named staff member;</li>
 *   <li>{@link #PATIENT_REPLY}: a reply from the patient's own number (not offered by the API yet: the
 *       confirmation SMS flow is a follow-up, so nothing can claim it without a stored message id).</li>
 * </ul>
 */
public enum PartnerSmsConsentMethod {
    VERBAL_ATTESTED,
    PATIENT_REPLY
}
