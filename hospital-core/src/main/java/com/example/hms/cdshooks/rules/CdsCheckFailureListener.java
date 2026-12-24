package com.example.hms.cdshooks.rules;

/**
 * Told when a medicine check broke and the order went on without it (QA D1121). {@code check} is the fixed code of the
 * check, never a medicine, a dose or a patient.
 */
@FunctionalInterface
public interface CdsCheckFailureListener {

    void checkFailed(String check);
}
