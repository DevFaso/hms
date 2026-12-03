package com.example.hms.enums;

/** Why an SMS one-time password was issued. A code proves only the purpose it was sent for. */
public enum PhoneOtpPurpose {
    /** Prove the patient owns the phone number typed at the registration desk. */
    REGISTRATION_PHONE_VERIFICATION,
    /** A patient's own account phone, proven by the code sent to it (#1470). */
    ACCOUNT_PHONE_CHANGE,
    /** QA D4806 (r82): prove the person at the desk holds the existing account their record is registered on. */
    EXISTING_ACCOUNT_LINK,
    /** QA D4803 (r82): prove the parent or guardian at the desk holds the account a minor's access is given to. */
    GUARDIAN_ACCESS_GRANT
}
