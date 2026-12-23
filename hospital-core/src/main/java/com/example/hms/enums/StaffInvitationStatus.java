package com.example.hms.enums;

/** Where an invitation to join a hospital's staff stands (V730). */
public enum StaffInvitationStatus {
    /** Sent; waiting for the invited person's answer until it expires. */
    PENDING,
    /** Accepted by the invited person: the assignment exists. */
    ACCEPTED,
    /** Declined by the invited person: nothing was granted. */
    DECLINED,
    /** Not answered in time (or nobody eligible could answer it): nothing was granted. */
    EXPIRED
}
