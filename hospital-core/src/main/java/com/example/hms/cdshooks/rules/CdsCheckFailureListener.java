package com.example.hms.cdshooks.rules;

/**
 * Told when a medicine check broke (QA D1121); what became of the order is the check's own matter. {@code check} is
 * the fixed code of the check, never a medicine, a dose or a patient.
 */
@FunctionalInterface
public interface CdsCheckFailureListener {

    void checkFailed(String check);
}
