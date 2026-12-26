package com.example.hms.enums;

/** Where an invitation to join a hospital's staff stands (V755). */
public enum StaffInvitationStatus {
    /** Sent; waiting for the invited person's answer until it expires. */
    PENDING,
    /** Accepted by the invited person: the assignment exists. */
    ACCEPTED,
    /**
     * Declined by the invited person: nothing was granted. Never shown to the inviting hospital, which reads it as
     * waiting, then expired: a refusal would tell it that the identifier has an account.
     */
    DECLINED,
    /** Not answered in time (or nobody eligible could answer it): nothing was granted. */
    EXPIRED,
    /** Taken back by an admin of the inviting hospital before an acceptance: nothing was granted. */
    WITHDRAWN
}
