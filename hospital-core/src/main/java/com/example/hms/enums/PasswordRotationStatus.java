package com.example.hms.enums;

/**
 * A user's password rotation status on the super-admin governance page.
 * QA r82 D4710: {@link #FORCE_REQUIRED} means the rotation date has been
 * reached; a password change pending for another reason (a reset forced by an
 * administrator, a temporary password) is {@link #RESET_PENDING}, so the status
 * never contradicts the due date shown next to it.
 */
public enum PasswordRotationStatus {
    HEALTHY,
    WARNING,
    RESET_PENDING,
    FORCE_REQUIRED
}
